//! Durable Nexus metadata indexes and bounded live original-source windows.
//! The Android host authenticates the explicit partner transport. This module
//! preserves its exact observations under the acquisition owner's signature;
//! it neither allocates canonical identities nor asserts partner availability.
use super::*;

fn transport_purpose(source:&Value)->Result<&str>{
    match (source.get("transportPurpose").and_then(Value::as_str),source.get("canonicalRole").and_then(Value::as_str)){
        (None,None)=>Ok("train_owned_candidate"),
        (Some("library_read"),Some("legacy-read-only-migration-source"))=>Ok("library_read"),
        _=>Err("E_PERMISSION: unsupported Nexus source transport authority".into()),
    }
}
fn declaration<'a>(configuration:&'a Value,name:&str)->Result<&'a Value>{let value=&configuration["corpora"][name];
    if value["kind"]!="nexus-snapshot"{return Err("E_TYPE: actual Nexus corpus declaration".into());}
    let source=&value["source"];if source["contract"]!="asterion.nexus-corpus/1"||source["sourceKind"]!="NEXUS"||source["claimsCanonicalTruth"]!=false{return Err("E_AUTHORITY: exact observed Nexus source contract".into());}
    for key in ["providerPackage","snapshotId","snapshotRevision","taxonomyRevision","canonicalAuthority","authorityEpoch"]{if operative::field(source,key)?.is_empty(){return Err("E_IDENTITY: immutable Nexus source identity".into());}}
    decode_hex::<32>(operative::field(source,"providerSigner")?)?;decode_hex::<32>(operative::field(source,"queryDigest")?)?;
    if value["count"].as_u64().is_none_or(|v|v==0)||value["count"]!=source["assetCount"]||value["pageSize"].as_u64().is_none_or(|v|v==0||v>512)||value["sourceChunkBytes"].as_u64().is_none_or(|v|v<4096){return Err("E_RESOURCE: exact nonempty Nexus corpus, page and source chunk layout".into());}
    match (value.get("preparations"),value.get("mimePreparations")){
        (Some(recipes),None) if recipes.as_array().is_some_and(|rows|!rows.is_empty())=>{},
        (None,Some(routes)) if routes.as_object().is_some_and(|map|!map.is_empty())=>{},
        _=>return Err("E_SCHEMA: supply exactly one nonempty Nexus preparation plan or exact MIME route map".into()),
    }
    if value["rightsReceipt"].as_str().is_none_or(str::is_empty)||value["purposes"].as_array().is_none_or(|v|!v.iter().any(|v|v=="train_owned_candidate")){return Err("E_PERMISSION: native acquisition needs an explicit original-source construction grant".into());}
    let transport=transport_purpose(source)?;
    if let Some(selected)=source.get("observedSelection"){
        if transport!="library_read"||operative::field(selected,"inventoryId")?.is_empty()||selected["count"]!=value["count"]||
            source["snapshotAssetCount"].as_u64().is_none_or(|n|n<value["count"].as_u64().unwrap_or(u64::MAX)){
            return Err("E_AUTHORITY: observed selection must retain exact embedded snapshot and population extents".into());
        }
        decode_hex::<32>(operative::field(selected,"digest")?)?;
    }else if source.get("snapshotAssetCount").is_some(){return Err("E_SCHEMA: ambiguous selected corpus extent".into());}
    Ok(value)
}
fn observed_selection_seed()->String{
    use sha2::{Digest,Sha256};format!("{:x}",Sha256::digest(b"ASTERION/observed-selection/1"))
}
fn observed_selection_step(previous:&str,asset:&Value,b:&mut Budget<'_>)->Result<String>{
    use sha2::{Digest,Sha256};
    decode_hex::<32>(previous)?;
    for key in ["assetRevision","metadataRevision","originalSha256"]{decode_hex::<32>(operative::field(asset,key)?)?;}
    let mut hash=Sha256::new();hash.update(b"ASTERION/observed-selection/1");
    for value in [previous,operative::field(asset,"assetRevision")?,operative::field(asset,"metadataRevision")?,
        operative::field(asset,"originalSha256")?,operative::field(asset,"assetId")?]{
        hash.update(b":");
        for block in value.as_bytes().chunks(8192){b.charge((block.len()as u64).div_ceil(16)+1,0)?;hash.update(block);}
    }
    Ok(format!("{:x}",hash.finalize()))
}
fn index_identity(value:&Value)->Result<Value>{
    let mut identity=json!({"source":value["source"],"count":value["count"],"pageSize":value["pageSize"],
        "sourceChunkBytes":value["sourceChunkBytes"],"preparations":value["preparations"],
        "rightsReceipt":value["rightsReceipt"],"purposes":value["purposes"]});
    if let Some(routes)=value.get("mimePreparations"){
        let fields=identity.as_object_mut().ok_or("E_INTERNAL: Nexus index identity object")?;
        fields.remove("preparations");
        fields.insert("mimePreparations".into(),routes.clone());
    }
    Ok(identity)
}
fn exact_mime(value:&str)->bool{
    let token=|part:&str|!part.is_empty()&&part.bytes().all(|c|c.is_ascii_alphanumeric()||
        matches!(c,b'!'|b'#'|b'$'|b'%'|b'&'|b'\''|b'+'|b'-'|b'.'|b'^'|b'_'|b'`'|b'|'|b'~'));
    value.split_once('/').is_some_and(|(family,subtype)|token(family)&&token(subtype))
}
fn validate_mime_preparations(declared:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(routes)=declared.get("mimePreparations") else {return Ok(());};
    let mut expected=None::<BTreeSet<&str>>;
    for(mime,route)in routes.as_object().ok_or("E_TYPE: exact MIME recipe map")?{
        b.branch()?;
        if !exact_mime(mime){return Err("E_SCHEMA: exact original MIME token required, not a pattern or default".into());}
        let mut fields=BTreeSet::new();
        let mut original=false;
        for recipe in route.as_array().filter(|rows|!rows.is_empty()).ok_or("E_TYPE: nonempty MIME preparation route")?{
            b.branch()?;
            match operative::field(recipe,"source")?{
                "original"=>original=true,
                "metadata"=>{},
                _=>return Err("E_TYPE: MIME preparation must consume original or exact paired metadata".into()),
            }
            if operative::field(recipe,"operation")?.is_empty(){
                return Err("E_SCHEMA: exact preparation operation on each MIME route".into());
            }
            for(name,pointer)in recipe["fields"].as_object().filter(|map|!map.is_empty()).ok_or("E_EVIDENCE: MIME preparation field bindings")?{
                b.branch()?;
                if name.is_empty()||!pointer.as_str().is_some_and(|p|p.starts_with('/'))||!fields.insert(name.as_str()){
                    return Err("E_CONFLICT: MIME route needs unique named output fields and exact pointers".into());
                }
            }
        }
        // This is one corpus. Switching decoders must not silently change
        // the input field roster consumed by its scheduled curriculum.
        if !original||expected.as_ref().is_some_and(|earlier|earlier!=&fields){
            return Err("E_EVIDENCE: MIME routes must consume their original and bind the same curriculum fields".into());
        }
        expected=Some(fields);
    }
    Ok(())
}
fn preparations_for_mime<'a>(declared:&'a Value,mime:&str)->Result<&'a Value>{
    if let Some(routes)=declared.get("mimePreparations"){
        routes.get(mime).ok_or_else(||"E_EVIDENCE: exact original MIME has no authorized preparation route".into())
    }else{
        Ok(&declared["preparations"])
    }
}
fn index_job(value:&Value)->Result<String>{Ok(format!("nexus-{}",operative::digest("native-nexus-index-identity",&index_identity(value)?)?))}
const INDEX_PAYLOAD_FIELDS:[&str;5]=["identity","count","pageSize","pages","complete"];

/// The signed state already owns the complete identity and page roster.
/// Transfer these fields into their historical canonical projection only
/// for the digest, then restore the authoritative state on either result.
fn with_index_payload<T>(state:&mut Value,inspect:impl FnOnce(&Value)->Result<T>)->Result<T>{
    let state=state.as_object_mut().ok_or("E_INTEGRITY: exact signed Nexus index state")?;
    if INDEX_PAYLOAD_FIELDS.iter().any(|key|!state.contains_key(*key)){
        return Err("E_INTEGRITY: signed Nexus index payload fields are incomplete".into());
    }
    let mut payload=json!({"schema":"asterion.nexus-acquisition-index/1","claimsCanonicalTruth":false});
    for key in INDEX_PAYLOAD_FIELDS{payload[key]=state.get_mut(key).expect("checked index payload field").take();}
    let result=inspect(&payload);
    for key in INDEX_PAYLOAD_FIELDS{*state.get_mut(key).expect("retained index payload field")=payload[key].take();}
    result
}
fn index_digest(session:&NativeSession,state:&mut Value,b:&mut Budget<'_>)->Result<String>{
    let extent=crate::native_program::value_bytes(state,b.limits.memory_bytes,0)?;
    let resident=extent.checked_add(4096).ok_or("E_LIMIT: exact Nexus index projection residency")?;
    let available=b.limits.memory_bytes.checked_sub(resident)
        .ok_or("E_RESOURCE_EXHAUSTED: exact Nexus index leaves no canonical workspace")?;
    let _resident=session.reserve_external(resident)?;
    b.charge(extent.div_ceil(16)+1,0)?;
    with_index_payload(state,|payload|{
        let scratch=operative::canonical_scratch(payload,&mut |work|b.charge(work.div_ceil(16),0))?;
        let scratch=scratch.checked_add(8192).filter(|n|*n<=available)
            .ok_or("E_RESOURCE_EXHAUSTED: bounded Nexus index canonical scratch")?;
        let _scratch=session.reserve_external(scratch)?;
        operative::digest_metered("native-nexus-corpus-index",payload,&mut |work|b.charge(work.div_ceil(16),0))
    })
}
/// A native original metadata page is content addressed by exactly the
/// canonical bytes being staged. The retained cursor can advance only
/// after the bounded, immutable, no-clobber page has reached durable storage.
fn persist_index_page<'work>(work:&'work Work,page:&Value,maximum:u64,b:&mut Budget<'_>)
    ->Result<(String,super::super::learning_cycle::WorkGrowth<'work>)>{
    let extent=operative::canonical_count_metered(page,&mut |work|b.charge(work,0))?;
    if extent==0||extent>maximum||extent>b.limits.memory_bytes/8{
        return Err("E_RESOURCE_EXHAUSTED: reduce Nexus metadata page size before starting this index".into());
    }
    b.charge(extent.checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: exact Nexus page encoding work")?,0)?;
    let mut census=work.observe_growth(b)?;
    census.admit_stage(extent,2)?;
    input_store::retain_output(b,extent)?;
    let mut staged=tempfile::NamedTempFile::new_in(&work.root)?;
    let digest={
        let mut writer=std::io::BufWriter::with_capacity(8192,staged.as_file_mut());
        let digest=operative::digest_write_metered("native-nexus-corpus-page",page,extent,&mut writer,&mut |work|b.charge(work,0))?;
        std::io::Write::flush(&mut writer)?;
        digest
    };
    let created=super::super::learning_cycle::persist_work_envelope(staged,
        &work.root.join(format!("corpus-page-{digest}.json")),extent,b)?;
    census.installed_page(extent,created)?;
    Ok((digest,census))
}

type CompactTraversal=super::super::learning_cycle::NexusIndexTraversal;
fn open_index(session:&NativeSession,configuration:&Value,name:&str,b:&mut Budget<'_>)->Result<(Work,Value,String,Option<CompactTraversal>)>{
    let declared=declaration(configuration,name)?;let work=Work::open(configuration,&index_job(declared)?,false)?;
    let open_memory=session.available_memory()?.min(b.limits.memory_bytes);
    let(mut state,traversal)=b.with_memory_cap(open_memory,|b|
        work.load_nexus_traversal(session.source.namespace(),&session.trust,b))?
        .ok_or("E_PENDING: actual Nexus metadata index not enumerated")?;
    if state["schema"]!="asterion.nexus-acquisition-index-state/1"||state["baseline"]!=session.source.revision()||state["identity"]!=index_identity(declared)?{return Err("E_REBASE_REQUIRED: Nexus index source, preparation recipe or owner revision changed".into());}
    if state["complete"]!=true||state["nextOrdinal"]!=declared["count"]{return Err("E_PENDING: exact Nexus metadata index is incomplete".into());}
    if let Some(selected)=declared["source"].get("observedSelection"){
        if state["observedSelectionChain"]!=selected["digest"]{return Err("E_INTEGRITY: signed native observed selection differs from the admitted population".into());}
    }
    let(digest,traversal)=match traversal{
        Some((roster,digest))=>(digest,Some(roster)),
        None=>(index_digest(session,&mut state,b)?,None)
    };
    if declared.get("indexDigest").is_some_and(|expected|expected!=&digest){return Err("E_STALE: authorized Nexus corpus index digest differs".into());}
    Ok((work,state,digest,traversal))
}
pub(super) fn info(session:&NativeSession,configuration:&Value,name:&str,b:&mut Budget<'_>)->Result<Value>{let(_work,state,digest,_traversal)=open_index(session,configuration,name,b)?;
    Ok(json!({"kind":"nexus-snapshot","source":state["identity"]["source"],"count":state["count"],"indexDigest":digest,"pageSize":state["pageSize"],"claimsCanonicalTruth":false}))
}
/// Scoped to one authorized work call. Keep only the current authenticated
/// index and metadata page, not one page or parsed row per Library original.
#[derive(Default)]
pub(super) struct IndexRead{current:Option<IndexCursor>}
struct IndexCursor{
    name:String,work:Work,state:Value,digest:String,traversal:Option<CompactTraversal>,bytes:u64,_held:memory::Reservation,
    page:Option<(u64,Value,u64,memory::Reservation)>,
}
fn read_index_page(root:&std::path::Path,pin:&str,maximum:u64,index:&Value,first:u64,count:u64,size:u64,b:&mut Budget<'_>)
    ->Result<(Value,u64)>{
    Digest::from_str(pin)?;
    let path=root.join(format!("corpus-page-{pin}.json"));
    b.check()?;
    if !std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_INTEGRITY: immutable Nexus metadata page file kind".into());}
    // Authenticate the same canonical bytes the publisher named, while they
    // are read under this caller's grants. Do not retain or hash a second
    // full canonical encoding beside the parsed signed index and page.
    let value=operative::transactions::read_pinned_json_bounded(&path,maximum,"native-nexus-corpus-page",pin,b)?;
    if size==0||first>=count||value["schema"]!="asterion.nexus-acquisition-page/1"||
        value.get("index")!=Some(index)||value["first"]!=first{
        return Err("E_INTEGRITY: signed Nexus metadata page identity changed".into());
    }
    let rows=value["rows"].as_array().ok_or("E_INTEGRITY: actual Nexus metadata rows")?;
    if rows.len()as u64!=(count-first).min(size){return Err("E_INTEGRITY: exact Nexus page coverage".into());}
    let bytes=crate::native_program::value_bytes(&value,b.limits.memory_bytes,0)?;
    b.charge(bytes.div_ceil(16)+1,0)?;
    Ok((value,bytes))
}
impl IndexRead{
    pub(super) fn sample(&mut self,session:&NativeSession,configuration:&Value,name:&str,ordinal:u64,b:&mut Budget<'_>)->Result<Value>{
        b.check()?;
        if self.current.as_ref().is_none_or(|cursor|cursor.name!=name){
            self.current=None;
            let(work,state,digest,traversal)=open_index(session,configuration,name,b)?;
            let roster=traversal.as_ref().map(CompactTraversal::memory).transpose()?.unwrap_or(0);
            let bytes=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?.checked_add(roster)
                .filter(|n|*n<=b.limits.memory_bytes).ok_or("E_RESOURCE_EXHAUSTED: exact Nexus traversal cursor")?;
            let held=session.reserve_external(bytes)?;
            self.current=Some(IndexCursor{name:name.to_owned(),work,state,digest,traversal,bytes,_held:held,page:None});
        }
        let cursor=self.current.as_mut().ok_or("E_INTERNAL: actual Nexus read cursor")?;
        let count=cursor.state["count"].as_u64().ok_or("E_INTEGRITY: Nexus index count")?;
        let size=cursor.state["pageSize"].as_u64().filter(|v|*v>0).ok_or("E_INTEGRITY: Nexus page size")?;
        if ordinal>=count{return Err("E_RANGE: exact Nexus sample ordinal".into());}
        let first=ordinal/size*size;
        if cursor.page.as_ref().is_none_or(|(cached,_,_,_)|*cached!=first){
            cursor.page=None;
            let page=usize::try_from(ordinal/size)?;
            let available=b.limits.memory_bytes.checked_sub(cursor.bytes)
                .ok_or("E_RESOURCE_EXHAUSTED: signed Nexus index and metadata page")?;
            let maximum=configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: exact metadata page grant")?;
            let(value,bytes)=b.with_memory_cap(available,|b|{
                let pin=match &cursor.traversal{
                    Some(traversal)=>std::borrow::Cow::Owned(traversal.page_pin(&cursor.work,page,b)?),
                    None=>std::borrow::Cow::Borrowed(cursor.state["pages"].get(page).and_then(Value::as_str)
                        .ok_or("E_INTEGRITY: exact signed Nexus page roster")?),
                };
                read_index_page(&cursor.work.root,&pin,maximum,&cursor.state["id"],first,count,size,b)
            })?;
            let held=session.reserve_external(bytes)?;
            cursor.page=Some((first,value,bytes,held));
        }
        let (_,value,page_bytes,_)=cursor.page.as_ref().ok_or("E_INTERNAL: actual authenticated Nexus page")?;
        let row=value["rows"].get(usize::try_from(ordinal-first)?).ok_or("E_INCOMPLETE: actual Nexus row")?;
        if row["ordinal"]!=ordinal{return Err("E_INTEGRITY: signed Nexus row ordinal does not match the page position".into());}
        let resident=cursor.bytes.checked_add(*page_bytes).ok_or("E_LIMIT: exact Nexus metadata residency")?;
        let remaining=b.limits.memory_bytes.checked_sub(resident)
            .ok_or("E_RESOURCE_EXHAUSTED: signed Nexus index and page leave no projection workspace")?
            .min(session.available_memory()?);
        let extent=crate::native_program::value_bytes(row,remaining,0)?;
        let source=crate::native_program::value_bytes(&cursor.state["identity"]["source"],remaining,0)?;
        let temporary=extent.checked_mul(3).and_then(|bytes|bytes.checked_add(source)).and_then(|bytes|bytes.checked_add(4096))
            .filter(|bytes|*bytes<=remaining).ok_or("E_RESOURCE_EXHAUSTED: copied Nexus metadata and digest workspace")?;
        let _projection=session.reserve_external(temporary)?;
        b.charge(temporary.div_ceil(16)+1,0)?;
        Ok(json!({"kind":"nexus-snapshot","source":cursor.state["identity"]["source"],"indexDigest":cursor.digest,
            "ordinal":ordinal,"sample":row,"sampleDigest":operative::digest("native-corpus-sample",row)?,"claimsCanonicalTruth":false}))
    }
}
const NEXUS_SOURCE_PIN_FIELDS:[&str;5]=["providerPackage","providerSigner","snapshotId","snapshotRevision","taxonomyRevision"];
const NEXUS_ASSET_PIN_FIELDS:[&str;11]=["assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime","metadata",
    "canonicalAssociations","observations","ratings","corrections"];
const NEXUS_OPTIONAL_PIN_FIELDS:[&str;3]=["provenance","groups","memoryRights"];
fn asset_receipt(source:&Value,asset:&Value)->Result<Value>{
    for field in ["assetId","assetRevision","metadataRevision","mime"]{if operative::field(asset,field)?.is_empty(){return Err("E_TYPE: original Nexus asset identity".into());}}
    decode_hex::<32>(operative::field(asset,"originalSha256")?)?;if asset["originalBytes"].as_u64().is_none(){return Err("E_TYPE: actual Nexus original byte extent".into());}
    if !asset["metadata"].is_object()||asset["generatedCanonicalTruth"]==true||asset["sourceGroups"].as_array().is_none_or(Vec::is_empty){return Err("E_EVIDENCE: attributed original Nexus metadata".into());}
    let mut result=json!({"contract":"asterion.nexus-corpus/1","sourceKind":"NEXUS","claimsCanonicalTruth":false});
    for key in NEXUS_SOURCE_PIN_FIELDS{result[key]=source[key].clone();}
    for key in NEXUS_ASSET_PIN_FIELDS.into_iter().chain(["sourceGroups"]){
        if matches!(key,"canonicalAssociations"|"observations"|"ratings"|"corrections"|"sourceGroups")&&!asset[key].is_array(){return Err("E_TYPE: canonical source associations and observations remain distinct arrays".into());}result[key]=asset[key].clone();
    }
    for key in NEXUS_OPTIONAL_PIN_FIELDS{if let Some(value)=asset.get(key){
        if (key=="groups"&&!value.is_array())||(key!="groups"&&!value.is_object()){return Err("E_TYPE: exact optional Nexus experience provenance and rights".into());}
        result[key]=value.clone();
    }}Ok(result)
}
fn add_projection_amount(left:u64,right:u64,cap:u64)->Result<u64>{
    left.checked_add(right).filter(|n|*n<=cap).ok_or_else(||"E_RESOURCE_EXHAUSTED: exact Nexus page metadata projection".into())
}
/// Admit the inevitable, authority-bearing copies before making them. The
/// row keeps provenance itself and per-source copies for its original and,
/// when declared, paired metadata. Irrelevant request fields do not expand
/// the output plan. The fixed allowances cover the finite wrapper maps.
fn row_projection_extent(declared:&Value,asset:&Value,cap:u64,b:&mut Budget<'_>)->Result<(u64,u64)>{
    let extent=|value:&Value|crate::native_program::value_bytes(value,cap,0);
    let route=preparations_for_mime(declared,operative::field(asset,"mime")?)?;
    let recipes=route.as_array().ok_or("E_TYPE: declared preparation recipes")?;
    let copies=if recipes.iter().any(|recipe|recipe["source"]=="metadata"){2}else{1};
    let fields=NEXUS_SOURCE_PIN_FIELDS.into_iter().map(|key|&declared["source"][key])
        .chain(NEXUS_ASSET_PIN_FIELDS.into_iter().chain(["sourceGroups"]).map(|key|&asset[key]))
        .chain(NEXUS_OPTIONAL_PIN_FIELDS.into_iter().filter_map(|key|asset.get(key)));
    let mut pin=8192u64;let mut key_child_scratch=0u64;let mut field_work=0u64;
    for value in fields{
        b.check()?;let bytes=extent(value)?;
        pin=add_projection_amount(pin,bytes,cap)?;
        field_work=add_projection_amount(field_work,bytes,cap)?;
        key_child_scratch=key_child_scratch.max(operative::canonical_scratch(value,&mut |w|b.charge(w.div_ceil(16)+1,0))?);
    }
    b.charge(field_work.div_ceil(16)+1,0)?;
    let provenance=add_projection_amount(add_projection_amount(pin,extent(&asset["provenance"])?,cap)?,2048,cap)?;
    let groups=extent(asset.get("groups").unwrap_or(&asset["sourceGroups"]))?;
    let rights=extent(&asset["memoryRights"])?;
    let mut source=8192u64;
    for width in [pin,provenance,groups,rights,extent(&asset["originalSha256"])?,extent(&asset["originalBytes"])?,
        extent(&asset["mime"])?,extent(&asset["assetId"])?]{
        source=add_projection_amount(source,width,cap)?;
    }
    let mut retained=8192u64;
    for width in [source.checked_mul(copies).ok_or("E_LIMIT: exact Nexus producer source copies")?,provenance,
        groups,rights,extent(route)?,extent(&declared["rightsReceipt"])?]{
        retained=add_projection_amount(retained,width,cap)?;
    }
    // The pinned source key temporarily owns the pin and only a small
    // native identity; canonical strings/maps still need measured scratch.
    let key=add_projection_amount(pin,add_projection_amount(key_child_scratch,24576,cap)?,cap)?;
    let peak=add_projection_amount(retained,pin,cap)?.max(key);
    Ok((retained,peak))
}
fn page_projection_extent(declared:&Value,assets:&[Value],cap:u64,b:&mut Budget<'_>)->Result<u64>{
    // Output vector slots and duplicate-id tree are admitted before either
    // allocation. The latter borrows keys from the measured input tree.
    let mut used=u64::try_from(assets.len())?.checked_mul(192).and_then(|n|n.checked_add(8192))
        .filter(|n|*n<=cap).ok_or("E_RESOURCE_EXHAUSTED: Nexus metadata page slots")?;
    let mut peak=used;
    for asset in assets{
        let remaining=cap.checked_sub(used).ok_or("E_RESOURCE_EXHAUSTED: Nexus metadata page projection")?;
        let (retained,row_peak)=row_projection_extent(declared,asset,remaining,b)?;
        peak=peak.max(add_projection_amount(used,row_peak,cap)?);
        used=add_projection_amount(used,retained,cap)?;
    }
    Ok(peak)
}
fn source_key(pin:&mut Value,identity:&Value,b:&mut Budget<'_>)->Result<String>{
    let mut input=json!({"nativeIdentity":identity});input["pin"]=pin.take();
    let result=operative::digest_metered("native-nexus-original-identity",&input,&mut |w|b.charge(w.div_ceil(16)+1,0));
    *pin=input["pin"].take();result
}
#[cfg(test)]
fn row(declared:&Value,asset:&Value,ordinal:u64)->Result<Value>{
    let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
    build_row(declared,asset,ordinal,&mut b)
}
fn build_row(declared:&Value,asset:&Value,ordinal:u64,b:&mut Budget<'_>)->Result<Value>{
    let mut pin=asset_receipt(&declared["source"],asset)?;
    let route=preparations_for_mime(declared,operative::field(&pin,"mime")?)?;
    let recipes=route.as_array().ok_or("E_TYPE: declared preparation recipes")?;
    let namespace=NamespaceId::mint()?;let original=SemanticId::mint(namespace)?;let metadata=SemanticId::mint(namespace)?;
    let identity=json!({"namespace":namespace.to_string(),"object":original.to_string(),"metadata":metadata.to_string(),"chunkBytes":declared["sourceChunkBytes"]});
    let key=source_key(&mut pin,&identity,b)?;
    let mut provenance=pin.get("provenance").cloned().unwrap_or_else(||json!({}));
    provenance["nexusOriginal"]=pin.clone();
    let groups=pin.get("groups").unwrap_or(&pin["sourceGroups"]);
    let mut source=json!({"key":key,"nativeIdentity":identity,"sha256":pin["originalSha256"],"bytes":pin["originalBytes"],
        "mime":pin["mime"],"canonicalAssetId":pin["assetId"],"provenance":provenance,"groups":groups});
    if let Some(rights)=pin.get("memoryRights"){source["memoryRights"]=rights.clone();}
    for preparation in recipes{if preparation["source"]!="original"&&preparation["source"]!="metadata"{return Err("E_TYPE: Nexus recipe must consume its actual original or actual paired metadata".into());}}
    let mut row=json!({"ordinal":ordinal,"partition":"construction","rightsReceipt":declared["rightsReceipt"],"groups":groups,"preparations":route});
    if let Some(rights)=pin.get("memoryRights"){row["memoryRights"]=rights.clone();}
    source["pin"]=pin;row["provenance"]=provenance;
    let mut sources=serde_json::Map::new();
    if recipes.iter().any(|recipe|recipe["source"]=="metadata"){
        let mut metadata=source.clone();metadata["kind"]=json!("nexus-metadata");sources.insert("metadata".into(),metadata);
    }
    source["kind"]=json!("nexus-original");sources.insert("original".into(),source);
    row["sources"]=Value::Object(sources);Ok(row)
}
pub(super) fn resolved_sample(row:&Value,configuration:&Value)->Result<Value>{let mut actual=row.clone();let sources=actual["sources"].as_object_mut().ok_or("E_TYPE: Nexus original-source declarations")?;
    for source in sources.values_mut(){if !matches!(source["kind"].as_str(),Some("nexus-original"|"nexus-metadata")){continue;}
        let key=operative::field(source,"key")?;let captured=&configuration["nexusRuntimeSources"][key];
        if captured["pin"]!=source["pin"]||captured["nativeIdentity"]!=source["nativeIdentity"]||!captured["handle"].is_object(){return Err("E_PENDING: current Nexus original window is not bound to the exact corpus source".into());}
        let metadata=source["kind"]=="nexus-metadata";let mut handle=captured["handle"].clone();
        if metadata{handle["object"]=captured["metadataObject"].clone();source["kind"]=json!("native-record");source["digest"]=captured["metadataDigest"].clone();}
        else{source["kind"]=json!("original-media");}source["resource"]=handle;
    }Ok(actual)
}

/// A transport window opens one immutable original per key, even when two
/// separately granted curriculum occurrences legitimately reference it.
fn add_original_requirement(result:&mut serde_json::Map<String,Value>,key:&str,
    requirement:Value,b:&mut Budget<'_>)->Result<()> {
    b.branch()?;
    let occurrence=json!({"corpus":requirement["corpus"],"ordinal":requirement["ordinal"]});
    if let Some(prior)=result.get_mut(key){
        let size=crate::native_program::value_bytes(&requirement,b.limits.memory_bytes,0)?;
        b.charge(size.div_ceil(16).saturating_add(1),0)?;
        for field in ["key","pin","nativeIdentity","purpose","transportPurpose","rightsReceipt"]{
            if prior[field]!=requirement[field]{
                return Err("E_CONFLICT: actual Nexus source identity has conflicting native bindings or rights".into());
            }
        }
        let occurrences=prior["occurrences"].as_array_mut().ok_or("E_INTEGRITY: exact original occurrence ledger")?;
        for entry in occurrences.iter(){b.charge(1,0)?;if *entry==occurrence{return Ok(());}}
        occurrences.push(occurrence);
    }else{
        let mut requirement=requirement;
        requirement["occurrences"]=json!([occurrence]);
        result.insert(key.to_owned(),requirement);
    }
    Ok(())
}

/// Renewing a shared object must never use its first aliased occurrence to
/// authorize a later expired or differently scoped construction grant.
fn admit_live_original_occurrences<'a>(configuration:&'a Value,requirement:&Value,now:u64,b:&mut Budget<'_>)->Result<&'a str>{
    let primary=operative::field(requirement,"corpus")?;
    let ordinal=requirement["ordinal"].as_u64().ok_or("E_TYPE: exact original occurrence ordinal")?;
    let root=declaration(configuration,primary)?;
    let purpose=transport_purpose(&root["source"])?;
    if requirement.get("transportPurpose").is_some_and(|v|v!=purpose)||
        requirement.get("rightsReceipt").is_some_and(|v|v!=&root["rightsReceipt"]){
        return Err("E_AUTHORITY: frozen original occurrence grant has changed".into());
    }
    let check=|name:&str,index:u64,b:&mut Budget<'_>|->Result<()>{
        b.branch()?;
        let source=declaration(configuration,name)?;
        if source["count"].as_u64().is_none_or(|n|index>=n)||
            source["notBefore"].as_u64().is_none_or(|time|time>now)||
            source["expires"].as_u64().is_none_or(|time|time<=now)||
            source["rightsReceipt"]!=root["rightsReceipt"]||transport_purpose(&source["source"])?!=purpose{
            return Err("E_PERMISSION: every original capture occurrence must retain its live construction authority".into());
        }
        Ok(())
    };
    if let Some(value)=requirement.get("occurrences"){
        let rows=value.as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: exact original occurrence roster")?;
        let mut seen=BTreeSet::new();
        for row in rows{
            let name=operative::field(row,"corpus")?;
            let index=row["ordinal"].as_u64().ok_or("E_TYPE: exact original occurrence ordinal")?;
            check(name,index,b)?;
            if !seen.insert((name,index)){return Err("E_INTEGRITY: duplicate exact original occurrence".into());}
        }
        if !seen.contains(&(primary,ordinal)){
            return Err("E_INTEGRITY: canonical original occurrence is missing from its retained roster".into());
        }
    }else{
        check(primary,ordinal,b)?; // Legacy singleton window.
    }
    Ok(purpose)
}

const CARRY_ONLY_ORIGINALS_PHASE:&str="carry-next";

fn exact_adjacent_overlap(required:&serde_json::Map<String,Value>,captured:&Value,next:&BTreeMap<&str,BTreeSet<u64>>,now:u64)->BTreeSet<String>{
    let mut keys=BTreeSet::new();
    for(key,row)in required{
        let previous=&captured[key];
        // This signed map key commits the whole immutable receipt. Fresh
        // binding below independently compares the entire actual receipt.
        if previous["key"].as_str()!=Some(key.as_str())||
            previous["pin"]["originalSha256"]!=row["pin"]["originalSha256"]||previous["nativeIdentity"]!=row["nativeIdentity"]||
            previous["pin"]["memoryRights"]["remember"]==false||previous["expires"].as_u64().is_none_or(|expires|expires<=now){
            continue;
        }
        let selected=|item:&Value|item["corpus"].as_str().zip(item["ordinal"].as_u64())
            .is_some_and(|(corpus,ordinal)|next.get(corpus).is_some_and(|ordinals|ordinals.contains(&ordinal)));
        if row.get("occurrences").map_or_else(||selected(row),|value|value.as_array().is_some_and(|rows|rows.iter().any(selected))){
            keys.insert(key.clone());
        }
    }
    keys
}

/// Carry only already authorized, physically bounded captures that the exact
/// next numerical window also needs. Optional lookahead uses metadata only.
pub(super) fn stage_adjacent_capture_overlap(session:&NativeSession,state:&mut Value,recipe:&Value,next_checkpoint:&Value,
    counts:&BTreeMap<String,u64>,stage_corpora:&BTreeMap<String,String>,b:&mut Budget<'_>)->Result<()>{
    if state["requiredOriginalsPhase"]!="acquisition"||state["requiredOriginalsStep"]!=state["acquisitionCheckpoint"]["step"]||
        state["capturedOriginals"].as_object().is_none_or(serde_json::Map::is_empty){return Ok(());}
    let Some(required)=state["requiredOriginals"].as_object()else{return Ok(());};
    let Some(slice)=recipe["stepsPerCheckpoint"].as_u64().filter(|n|*n>0&&*n<=512)else{return Ok(());};
    let stages=stage_corpora.len()as u64;
    let longest=stage_corpora.keys().map(String::len).max().unwrap_or(0)as u64;
    if stages>512||longest>4096||required.len()>512{return Ok(());}
    let mut occurrences=required.len()as u64;
    for row in required.values(){
        occurrences=occurrences.saturating_add(row["occurrences"].as_array().map_or(0,Vec::len)as u64);
        if occurrences>4096{return Ok(());}
    }
    let bytes=(slice+stages).saturating_mul(1024+longest).saturating_add(256*required.len()as u64+4096);
    let work=slice.saturating_mul(stages+32+longest.div_ceil(16)).saturating_add(occurrences*128+4096);
    if bytes>b.limits.memory_bytes/16||work>b.limits.work.saturating_sub(b.work)/4{return Ok(());}
    let Ok(_held)=session.reserve_external(bytes)else{return Ok(());};
    b.charge(work,0)?;
    let Ok(window)=expected_window(recipe,next_checkpoint,counts)else{return Ok(());};
    let mut next=BTreeMap::<&str,BTreeSet<u64>>::new();
    for(stage,ordinal)in &window{
        let Some(corpus)=stage_corpora.get(stage)else{return Ok(());};
        next.entry(corpus.as_str()).or_default().insert(*ordinal);
    }
    let Ok(now)=current_corpus_time(session)else{return Ok(());};
    let keys=exact_adjacent_overlap(required,&state["capturedOriginals"],&next,now);
    if !keys.is_empty(){
        // Reuse the consumed window's signed roster, as a shrinking cleanup
        // subset. This sentinel can never authorize a bind; the next actual
        // requirements call must replace it with a new live selection.
        state["requiredOriginals"].as_object_mut().ok_or("E_INTEGRITY: exact consumed original window")?.retain(|key,_|keys.contains(key));
        state["requiredOriginalsPhase"]=json!(CARRY_ONLY_ORIGINALS_PHASE);
    }
    Ok(())
}

/// Freeze the post-transition capture policy inside the same signed job
/// checkpoint as the new phase/cursor. Physical retirement may only follow
/// successful publication of that pointer and can be replayed after a crash.
pub(super) fn stage_window_release(state:&mut Value,previous:&str)->Result<()> {
    if state["requiredOriginalsPhase"]==CARRY_ONLY_ORIGINALS_PHASE&&
        (state["phase"]!="acquisition"||state["paused"]==true){
        state["requiredOriginalsPhase"]=Value::Null;
    }
    if previous=="proposal"&&state["phase"]=="acquisition"{
        state["proposalOriginals"]=state["requiredOriginals"].clone();
    }
    if let Some(captures)=state.get("capturedOriginals").filter(|row|!row.is_null()){
        if !captures.as_object().ok_or("E_INTEGRITY: exact native capture roster")?.is_empty(){
            state["originalWindowRelease"]=json!(true);
        }
    }
    Ok(())
}

// The only producer of these private names is import_resource_capture.
// The pinned old tempfile builder issued six alphanumeric characters;
// new capture explicitly uses its longer owned staging-name grammar.
fn abandoned_original_capture(name:&str)->bool{
    use super::super::input::{NEXUS_SOURCE_PENDING_PREFIX,NEXUS_SOURCE_PENDING_RANDOM};
    name.strip_prefix(NEXUS_SOURCE_PENDING_PREFIX).is_some_and(|id|
        (id.len()==6||id.len()==NEXUS_SOURCE_PENDING_RANDOM)&&id.bytes().all(|v|v.is_ascii_alphanumeric()))
}
/// Reconcile a killed original import before admitting the next one.
/// Called only from the exclusive bind-original Work transition. Staging
/// names are never source authority. Even when a staging file shares an
/// inode with a successfully installed original, unlink only that staging
/// name, never the canonical original, donor link, or any signed state.
fn original_capture_inventory(work:&Work,b:&mut Budget<'_>)->Result<(u64,u64)>{
    if !std::fs::symlink_metadata(&work.root)?.file_type().is_dir(){
        return Err("E_PERMISSION: private original capture work must be a regular directory".into());
    }
    let mut retired=false;
    let observed=(||->Result<(u64,u64)>{
        let(mut files,mut source,mut journal)=(0u64,0u64,0u64);
        for entry in std::fs::read_dir(&work.root)?{
            b.charge(1,0)?;
            files=files.checked_add(1).filter(|n|*n<=Work::entry_limit(work.storage)).ok_or("E_RESOURCE_EXHAUSTED: learning work directory entries")?;
            let entry=entry?;
            if !entry.file_type()?.is_file(){return Err("E_PERMISSION: unexpected learning work subdirectory, symlink or special file".into());}
            let name=entry.file_name();let name=name.to_string_lossy();
            if abandoned_original_capture(&name){
                b.check()?;
                std::fs::remove_file(entry.path())?;
                retired=true;
                continue;
            }
            let length=entry.metadata()?.len();
            journal=journal.checked_add(length).ok_or("E_LIMIT: learning work storage")?;
            if name.starts_with("source-"){source=source.checked_add(length).ok_or("E_LIMIT: source cache residency")?;}
        }
        Ok((source,journal))
    })();
    let synced=if retired{operative::durable::sync_directory(&work.root)}else{Ok(())};
    let actual=observed?;synced?;Ok(actual)
}

// A signed index is shared across jobs, including its exact source namespace.
// The live dependency registry has one path per namespace. Do not let a
// different job replace that path while the first capture is still registered.
fn admit_nexus_capture_path(registered:Option<&std::path::Path>,target:&std::path::Path)->Result<()> {
    if registered.is_some_and(|path|path!=target){
        return Err("E_CONFLICT: original namespace is still live in another acquisition job; use an isolated native session".into());
    }
    Ok(())
}

// Every recipient has its own live transport grant and its own private file
// name. A sibling may only offer the same authenticated immutable capture;
// its native lease, curriculum and usage receipts never cross the boundary.
fn sibling_capture<'a>(donor:&'a Value,receiver:&Value,id:&str,key:&str,required:&Value,now:u64)->Result<Option<(&'a Value,&'a str)>>{
    if donor["schema"]!="asterion.native-corpus-acquisition/1"||donor["id"]!=id||donor["id"]==receiver["id"]||
        ["owner","baseline","scope"].iter().any(|field|donor[*field]!=receiver[*field]){
        return Ok(None);
    }
    let Some(capture)=donor["capturedOriginals"].get(key).filter(|v|v.is_object())else{return Ok(None);};
    if capture["pin"]!=required["pin"]||capture["nativeIdentity"]!=required["nativeIdentity"]||
        capture["expires"].as_u64().is_none_or(|expires|expires<=now){
        return Ok(None);
    }
    let retained=donor["requiredOriginals"].get(key).or_else(||donor["proposalOriginals"].get(key));
    let Some(prior)=retained else{return Ok(None);};
    if ["key","pin","nativeIdentity","transportPurpose"].iter().any(|field|prior[*field]!=required[*field]){
        return Ok(None);
    }
    let(_,revision,_)=retiring_capture(key,capture)?;
    Ok(Some((prior,revision)))
}
/// A durable cleanup row may retire only its own recorded private capture,
/// never a canonical or unrelated dependency with a reused transport handle.
fn retiring_capture<'a>(key:&str,row:&'a Value)->Result<(&'a str,&'a str,NamespaceId)>{
    let handle=&row["handle"];let identity=&row["nativeIdentity"];
    let namespace=operative::field(handle,"namespace")?;let parsed=NamespaceId::from_str(namespace)?;
    let revision=operative::field(handle,"revision")?;Digest::from_str(revision)?;
    let object=SemanticId::from_str(operative::field(handle,"object")?)?;
    let metadata=SemanticId::from_str(operative::field(row,"metadataObject")?)?;
    if row["key"]!=key||identity["namespace"]!=namespace||identity["object"]!=handle["object"]||
        identity["metadata"]!=row["metadataObject"]||object.namespace!=parsed||metadata.namespace!=parsed||object==metadata{
        return Err("E_INTEGRITY: durable retirement differs from its exact captured original namespace and objects".into());
    }
    Ok((namespace,revision,parsed))
}

/// Share only one exact authenticated bank count within an activation. The
/// graph still has independent stage cursors and real preparations.
fn curriculum_bank_counts(recipe:&Value,mut bank:impl FnMut(&str,&mut Budget<'_>)->Result<u64>,b:&mut Budget<'_>)
    ->Result<(BTreeMap<String,u64>,BTreeMap<String,String>)>{
    let mut counts=BTreeMap::new();let mut corpora=BTreeMap::new();
    let mut bank_counts=BTreeMap::<&str,u64>::new();
    for stage in recipe["stages"].as_array().ok_or("E_TYPE: actual acquired curriculum")?{
        b.branch()?;
        let corpus=operative::field(stage,"corpus")?;
        let count=match bank_counts.entry(corpus){
            std::collections::btree_map::Entry::Occupied(previous)=>*previous.get(),
            std::collections::btree_map::Entry::Vacant(slot)=>{
                let count=bank(corpus,b)?;
                slot.insert(count);count
            }
        };
        let name=operative::field(stage,"name")?;
        counts.insert(name.to_owned(),count);corpora.insert(name.to_owned(),corpus.to_owned());
    }
    Ok((counts,corpora))
}

fn index_status_receipt(name:&str,declared:&Value,state:&Value,digest:Option<String>)->Value{
    json!({"protocol":"asterion.nexus-acquisition-index/1","corpus":name,"source":declared["source"],
        "nextOrdinal":state["nextOrdinal"],"count":state["count"],"pageSize":state["pageSize"],
        "complete":state["complete"],"indexDigest":digest,"canonicalWrite":false,"originalMediaCopied":false})
}
impl NativeSession{
    pub(super) fn nexus_index(&mut self,configuration:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{let name=operative::field(q,"corpus")?;let declared=declaration(configuration,name)?;
        let operation=operative::field(q,"operation")?;let id=index_job(declared)?;let work=Work::open(configuration,&id,operation!="index-status")?;
        // Status and an already-existing start never edit the roster.
        // Authenticate the compact owner transcript, not the historical Vec.
        // A first start still holds the exclusive lock and creates the same
        // initial exact signed state through the existing writer.
        let (current,roster,projected_digest)=if matches!(operation,"index-status"|"index-start"){
            let memory=self.available_memory()?.min(b.limits.memory_bytes);
            match b.with_memory_cap(memory,|b|work.load_nexus_traversal(self.source.namespace(),&self.trust,b))?{
                Some((state,projection))=>(Some(state),None,projection.map(|(_,digest)|digest)),
                None=>(None,None,None),
            }
        }else{
            match work.load_nexus_index(self.source.namespace(),&self.trust,b)?{
                Some((state,roster))=>(Some(state),roster,None),
                None=>(None,None,None),
            }
        };
        let existed=current.is_some();
        if operation=="index-start"&&!existed{validate_mime_preparations(declared,b)?;}
        let identity=index_identity(declared)?;
        if current.as_ref().is_some_and(|state|state["identity"]!=identity||state["baseline"]!=self.source.revision()||state["schema"]!="asterion.nexus-acquisition-index-state/1"){return Err("E_REBASE_REQUIRED: immutable Nexus index source or recipe changed".into());}
        let mut state=if let Some(current)=current{current}else if operation=="index-start"{json!({"schema":"asterion.nexus-acquisition-index-state/1","id":id,"owner":self.source.namespace(),"baseline":self.source.revision(),"identity":identity,"count":declared["count"],"pageSize":declared["pageSize"],"nextOrdinal":0,"pages":[],"complete":false,"sequence":0})}else{return Err("E_PENDING: start the actual Nexus metadata index first".into());};
        let mut growth=None;
        if operation=="index-page"{
            if state["complete"]==true{return Err("E_CONFLICT: sealed corpus index cannot accept more pages".into());}let first=q["first"].as_u64().ok_or("E_TYPE: exact metadata page ordinal")?;let size=declared["pageSize"].as_u64().ok_or("E_TYPE: metadata page size")?;
            let count=declared["count"].as_u64().ok_or("E_TYPE: metadata corpus count")?;let assets=q["assets"].as_array().ok_or("E_TYPE: actual Nexus snapshot metadata rows")?;
            if first!=state["nextOrdinal"]||first>=count||assets.len()as u64!=(count-first).min(size){return Err("E_CONFLICT: exact metadata cursor or page extent changed".into());}
            let selected=declared["source"].get("observedSelection").is_some();
            let mut chain=if selected&&first!=0{operative::field(&state,"observedSelectionChain")?.to_owned()}else{observed_selection_seed()};
            let state_bytes=crate::native_program::value_bytes(&state,b.limits.memory_bytes,0)?;
            let request_bytes=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
            let projection_cap=b.limits.memory_bytes.checked_sub(state_bytes).and_then(|n|n.checked_sub(request_bytes))
                .ok_or("E_RESOURCE_EXHAUSTED: exact Nexus metadata page input and signed state")?
                .min(self.available_memory()?.saturating_sub(state_bytes));
            let projection=page_projection_extent(declared,assets,projection_cap,b)?;
            let _retained=self.reserve_external(projection)?;
            let mut rows=Vec::new();rows.try_reserve_exact(assets.len())?;
            let mut seen=BTreeSet::new();for(index,asset)in assets.iter().enumerate(){
                b.branch()?;if !seen.insert(operative::field(asset,"assetId")?){return Err("E_IDENTITY: duplicate actual asset within snapshot page".into());}
                if selected{chain=observed_selection_step(&chain,asset,b)?;}
                rows.push(build_row(declared,asset,first+index as u64,b)?);
            }
            drop(seen);
            if selected{state["observedSelectionChain"]=json!(chain);}
            let mut page=json!({"schema":"asterion.nexus-acquisition-page/1","index":id,"first":first});
            page["rows"]=Value::Array(rows);
            let page_bytes=crate::native_program::value_bytes(&page,projection,0)?;
            let scratch=operative::canonical_scratch(&page,&mut |work|b.charge(work.div_ceil(16),0))?;
            let held=page_bytes.checked_add(scratch).and_then(|n|n.checked_add(32768))
                .filter(|n|*n<=projection_cap).ok_or("E_RESOURCE_EXHAUSTED: exact Nexus page and canonical staging workspace")?;
            let _staging=self.reserve_external(held.saturating_sub(projection))?;
            let maximum=configuration["maximumStateBytes"].as_u64().ok_or("E_RESOURCE: source metadata page storage")?;
            let (digest,census)=persist_index_page(&work,&page,maximum,b)?;
            growth=Some(census);
            drop(page);drop(_staging);drop(_retained);
            state["pages"].as_array_mut().ok_or("E_INTEGRITY: metadata index page list")?.push(json!(digest));state["nextOrdinal"]=json!(first+assets.len()as u64);
        }else if operation=="index-seal"{
            if state["nextOrdinal"]!=state["count"]{return Err("E_INCOMPLETE: source enumeration has not covered the exact immutable snapshot or selection".into());}
            if let Some(selected)=declared["source"].get("observedSelection"){
                if state["observedSelectionChain"]!=selected["digest"]{return Err("E_INTEGRITY: native index differs from the exact admitted observed selection".into());}
            }
            state["complete"]=json!(true);
        }
        else if !matches!(operation,"index-start"|"index-status"){return Err("E_UNSUPPORTED: Nexus metadata index operation".into());}
        if operation=="index-page"||operation=="index-seal"||operation=="index-start"&&!existed{
            work.save_nexus_index(&mut state,self.signing.as_ref().ok_or("E_AUTHORITY: actual metadata index owner")?,growth,roster.as_ref(),b)?;
        }
        let digest=if state["complete"]==true{
            Some(match projected_digest{Some(digest)=>digest,None=>index_digest(self,&mut state,b)?})
        }else{None};
        let result=index_status_receipt(name,declared,&state,digest);b.output(&result)?;Ok(result)
    }

    fn nexus_needed(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,Option<Value>)>{let profile=self.corpus_profile(b)?;let mut selected=BTreeSet::new();let mut acquisition_slice=None;
        if super::artwork_inheritance_pending(state)||self.seed_initialization_pending(state){return Ok((json!({}),None));}
        match state["phase"].as_str(){
            Some("proposal")=>{for row in state["request"]["evidence"].as_array().ok_or("E_TYPE: actual architecture source selections")?{selected.insert((operative::field(row,"corpus")?.to_owned(),row["ordinal"].as_u64().ok_or("E_TYPE: original source ordinal")?));}},
            Some("acquisition")=>{let(_,enrollment)=self.corpus_enrollment(&profile,operative::field(&state["request"],"acquisitionOperation")?,b)?;let checked=self.admit_effective_corpus_proposal(configuration,&profile,&enrollment,state,b)?;
                let(counts,corpora)=curriculum_bank_counts(&checked.recipe,|corpus,b|{
                    let actual=self.corpus_info(configuration,corpus,b,cancel)?;
                    actual["count"].as_u64().ok_or_else(||"E_TYPE: acquired curriculum corpus extent".into())
                },b)?;
                let maximum=super::corpus_acquisition::effective_proposal(state)["acquisition"]["maximum_sample_bytes"].as_u64().ok_or("E_MODEL: admitted original-window sample extent")?;
                let slice=scheduling::plan(&checked.recipe,&state["acquisitionCheckpoint"],&state["progress"],maximum,scheduling::capture_ceiling(state)?,b)?;
                for(stage,ordinal)in expected_window_admitted(&checked.recipe,&state["acquisitionCheckpoint"],&counts,Some(&slice))?{selected.insert((corpora[&stage].clone(),ordinal));}
                acquisition_slice=Some(slice.receipt().clone());},
            Some("fitting"|"assembly")=>{return Ok((state.get("proposalOriginals").cloned().unwrap_or_else(||json!({})),None));},
            _=>return Ok((json!({}),None)),
        }
        let mut result=serde_json::Map::new();let mut retained=0u64;
        let mut index=IndexRead::default();
        for(corpus,ordinal)in selected{let declaration=&configuration["corpora"][&corpus];
            if declaration["kind"]!="nexus-snapshot"{continue;}
            require_corpus_construction_right(declaration,current_corpus_time(self)?)?;
            let row=index.sample(self,configuration,&corpus,ordinal,b)?;
            if state["phase"]=="proposal"{
                let reference=state["request"]["evidence"].as_array().ok_or("E_TYPE: initial source selections")?.iter()
                    .find(|r|r["corpus"]==corpus&&r["ordinal"]==ordinal).ok_or("E_INTEGRITY: actual initial Nexus selection")?;
                if is_character_metric_reference(reference,operative::field(&state["request"],"derivative")?)?{
                    return Err("E_PERMISSION: Nexus construction snapshots are not calibrated Character evidence banks".into());
                }
                selected_source_roots(reference,&row,b)?;
            }
            for source in row["sample"]["sources"].as_object().ok_or("E_TYPE: exact original requirements")?.values(){let key=operative::field(source,"key")?;
                let requirement=json!({"key":key,"corpus":corpus,"ordinal":ordinal,"pin":source["pin"],"nativeIdentity":source["nativeIdentity"],
                    "purpose":"train_owned_candidate","transportPurpose":transport_purpose(&declaration["source"])?,"rightsReceipt":declaration["rightsReceipt"]});
                let bytes=crate::native_program::value_bytes(&requirement,b.limits.memory_bytes,0)?;
                retained=retained.checked_add(bytes.checked_add(1024).ok_or("E_LIMIT: original capture occurrence extent")?)
                    .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact original window and occurrences")?;
                add_original_requirement(&mut result,key,requirement,b)?;
            }
        }Ok((Value::Object(result),acquisition_slice))
    }
    pub(super) fn nexus_requirements(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{let (required,slice)=self.nexus_needed(configuration,state,b,cancel)?;
        state["requiredOriginals"]=required.clone();state["requiredOriginalsPhase"]=state["phase"].clone();state["requiredOriginalsStep"]=state["acquisitionCheckpoint"]["step"].clone();
        state["requiredAcquisitionSlice"]=slice.unwrap_or(Value::Null);
        let result=json!({"protocol":"asterion.nexus-acquisition-window/1","job":state["id"],"phase":state["phase"],"sources":required,"acquisitionSlice":state["requiredAcquisitionSlice"],"sourceRevision":self.source.revision(),"canonicalWrite":false,"originalMediaCopied":false});b.output(&result)?;Ok(result)
    }
    fn link_sibling_nexus_capture(&self,configuration:&Value,state:&Value,id:&str,key:&str,required:&Value,
        path:&std::path::Path,available:u64,expected:Option<&str>,now:u64,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Option<String>>{
        if state["id"]==id||path.try_exists()?{return Ok(None);}
        // Never let an optional donor scan monopolize the receiving job's
        // live grant. Charge actual meters even when the donor is unavailable.
        let mut limits=b.limits.clone();
        limits.work=(limits.work.saturating_sub(b.work)/4).min(24_000_000);
        limits.read_bytes=(limits.read_bytes.saturating_sub(b.read_bytes)/4).min(4<<20);
        limits.branches=(limits.branches.saturating_sub(b.branches)/4).min(4096);
        limits.memory_bytes=(limits.memory_bytes.min(self.available_memory()?)/4).min(16<<20);
        if limits.work<6_500_000||limits.read_bytes<4096||limits.memory_bytes<1<<20{return Ok(None);}
        let Ok(_held)=self.reserve_external(limits.memory_bytes)else{return Ok(None);};
        let mut local=Budget::new(limits,cancel);
        let attempted=(||->Result<Option<String>>{
            // The target Work is already exclusively locked. Work::open
            // acquires this sibling read lock without waiting, so simultaneous
            // cross-offers degrade to the ordinary capture path.
            let donor=Work::open(configuration,id,false)?;
            if !std::fs::symlink_metadata(&donor.root)?.file_type().is_dir(){return Ok(None);}
            let Some(saved)=donor.load(self.source.namespace(),&self.trust,&mut local)? else{return Ok(None);};
            let Some((prior,revision))=sibling_capture(&saved,state,id,key,required,now)? else{return Ok(None);};
            admit_live_original_occurrences(configuration,prior,now,&mut local)?;
            if expected.is_some_and(|pin|pin!=revision){return Ok(None);}
            let from=donor.root.join(path.file_name().ok_or("E_PATH: exact acquisition source file")?);
            let meta=std::fs::symlink_metadata(&from)?;
            if !meta.file_type().is_file()||meta.len()>available{return Ok(None);}
            local.charge(1,0)?;local.check()?;
            if std::fs::hard_link(&from,path).is_err(){return Ok(None);}
            // The target journal still owns this new link. Its normal
            // independent reopen below supplies byte/range/metadata checks.
            Ok(Some(revision.to_owned()))
        })();
        let linked=attempted.unwrap_or(None);
        let settled=(||->Result<()>{
            b.charge(local.work,local.read_bytes)?;
            b.branches=b.branches.checked_add(local.branches).filter(|n|*n<=b.limits.branches)
                .ok_or("E_RESOURCE_EXHAUSTED: exact sibling index accounting")?;
            if linked.is_some(){operative::durable::sync_directory(path.parent().ok_or("E_PATH: exact acquisition source parent")?)?;}
            Ok(())
        })();
        if let Err(error)=settled{
            if linked.is_some(){
                // Only this call minted the receiving path. Do not retain
                // an unadmitted link if accounting or durability rejects it.
                std::fs::remove_file(path)?;
                operative::durable::sync_directory(path.parent().ok_or("E_PATH: exact acquisition source parent")?)?;
            }
            return Err(error);
        }
        Ok(linked)
    }

    pub(super) fn nexus_bind_original(&mut self,work:&Work,configuration:&Value,state:&mut Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        if state["requiredOriginalsPhase"]!=state["phase"]||state["requiredOriginalsStep"]!=state["acquisitionCheckpoint"]["step"]{return Err("E_STALE: exact source window must be selected for the current acquisition checkpoint".into());}
        let key=operative::field(q,"key")?;let required=state["requiredOriginals"].get(key).cloned().ok_or("E_PERMISSION: original source is outside the actual next curriculum window")?;
        let current=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs();
        let transport=admit_live_original_occurrences(configuration,&required,current,b)?;
        if crate::native_session::input::immutable_nexus_receipt(&q["sourceReceipt"])?!=required["pin"]||
            q["sourceReceipt"]["purpose"]!=transport{return Err("E_AUTHORITY: actual renewed Nexus original grant retargeted frozen evidence".into());}
        let maximum=configuration["maximumOriginalCacheBytes"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: explicit bounded active-source cache grant")?;
        let maximum_work=configuration["maximumOriginalReadWork"].as_u64().filter(|v|*v>0).ok_or("E_RESOURCE: finite actual original read-work allowance")?;
        let identity=&required["nativeIdentity"];let namespace=NamespaceId::from_str(operative::field(identity,"namespace")?)?;let object=SemanticId::from_str(operative::field(identity,"object")?)?;let metadata=SemanticId::from_str(operative::field(identity,"metadata")?)?;
        let path=work.root.join(format!("source-{namespace}.asterion"));
        admit_nexus_capture_path(self.dependency_paths.get(&namespace.to_string()).map(|registered|registered.as_path()),&path)?;
        let bytes=required["pin"]["originalBytes"].as_u64().ok_or("E_TYPE: exact original byte extent")?;
        if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: original source exceeds the current explicit cache grant".into());}
        let (current,journal)=original_capture_inventory(work,b)?;
        let available=if path.exists(){std::fs::metadata(&path)?.len()}else{let remaining=maximum.checked_sub(current).filter(|v|*v>bytes).ok_or("E_RESOURCE_EXHAUSTED: current captured sources and next source cannot coexist in the granted cache")?;
            let metadata=crate::native_program::value_bytes(&required["pin"],b.limits.memory_bytes,0)?;let chunk=identity["chunkBytes"].as_u64().filter(|v|*v>0).ok_or("E_TYPE: fixed original chunks")?;
            let admitted=bytes.checked_add(bytes.div_ceil(chunk).checked_mul(8192).ok_or("E_LIMIT: original chunk directory")?).and_then(|v|v.checked_add(metadata.checked_mul(16)?)).and_then(|v|v.checked_add(262144)).ok_or("E_LIMIT: original source cache bound")?.min(remaining);
            if journal.checked_add(admitted).is_none_or(|n|n>work.storage){
                return Err("E_RESOURCE_EXHAUSTED: actual retained learning work exceeds storage grant".into());
            }
            admitted};
        let expected=state["capturedOriginals"][key]["handle"]["revision"].as_str().map(str::to_owned);
        let mut reused=if let Some(id)=q["reuseFromJob"].as_str(){
            self.link_sibling_nexus_capture(configuration,state,id,key,&required,&path,available,expected.as_deref(),
                std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs(),b,cancel)?
        }else{None};
        let mut capture=crate::native_session::input::Capture{namespace,object,metadata,path,chunk_bytes:identity["chunkBytes"].as_u64().ok_or("E_TYPE: fixed original chunk layout")?,maximum_file_bytes:available,maximum_work,
            expected_revision:reused.clone().or_else(||expected.clone())};
        let request=json!({"path":q["path"],"mime":required["pin"]["mime"],"filename":required["pin"]["assetId"],"maximumBytes":bytes,"expectedBytes":bytes,"expectedSha256":required["pin"]["originalSha256"],"sourceReceipt":q["sourceReceipt"],"purpose":"Nexus native acquisition original"});
        let result=match self.import_resource_capture(&request,b,cancel,Some(&capture)){
            Ok(actual)=>actual,
            Err(error) if reused.take().is_some()=>{
                // Only this call's new link is eligible. A bad optional
                // sibling cannot pin the receiving job to its damaged file.
                std::fs::remove_file(&capture.path)?;operative::durable::sync_directory(&work.root)?;
                b.check()?;let _=error;capture.expected_revision=expected;
                self.import_resource_capture(&request,b,cancel,Some(&capture))?
            }
            Err(error)=>return Err(error),
        };
        let mut handle=serde_json::Map::new();for field in ["namespace","revision","object","lease","lease_epoch","generation","selector"]{handle.insert(field.to_owned(),result[field].clone());}
        let captured=json!({"key":key,"pin":required["pin"],"nativeIdentity":identity,"handle":handle,"metadataObject":result["metadataObject"],"metadataDigest":result["metadataDigest"],"expires":result["sourceGrantExpires"],"retainedNativeBytes":result["retainedNativeBytes"]});
        if !state["capturedOriginals"].is_object(){state["capturedOriginals"]=json!({});}state["capturedOriginals"][key]=captured.clone();
        if let Some(assets)=state["mediaAssets"].as_object_mut(){for asset in assets.values_mut(){if asset["resource"]["namespace"]==captured["handle"]["namespace"]{let object=asset["resource"]["object"].clone();asset["resource"]=captured["handle"].clone();asset["resource"]["object"]=object;}}}
        Ok(json!({"protocol":"asterion.nexus-acquisition-bound-original/1","job":state["id"],"key":key,"handle":captured["handle"],"expires":captured["expires"],"retainedNativeBytes":captured["retainedNativeBytes"],"originalPayloadBytesRead":result["originalPayloadBytesRead"],
            "nativeInputPackageBuilt":result["nativeInputPackageBuilt"],"reusedFromAuthenticatedJob":reused.is_some(),"canonicalWrite":false}))
    }
    pub(super) fn nexus_runtime_configuration(&self,configuration:&Value,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{let (required,_slice)=self.nexus_needed(configuration,state,b,cancel)?;
        let current=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs();for(key,pin)in required.as_object().ok_or("E_TYPE: exact live source window")?{
            admit_live_original_occurrences(configuration,pin,current,b)?;
            let captured=&state["capturedOriginals"][key];if captured["pin"]!=pin["pin"]||captured["nativeIdentity"]!=pin["nativeIdentity"]||captured["expires"].as_u64().is_none_or(|v|v<=current){return Err("E_PENDING: acquire or renew the exact Nexus source window before native continuation".into());}
            self.source_at(operative::field(&captured["handle"],"namespace")?,operative::field(&captured["handle"],"revision")?)?;
        }
        let mut result=configuration.clone();result["nexusRuntimeSources"]=state.get("capturedOriginals").cloned().unwrap_or_else(||json!({}));Ok(result)
    }
    pub(super) fn nexus_release_window(&mut self,work:&Work,state:&mut Value,b:&mut Budget<'_>)->Result<()> {
        if state["originalWindowRelease"]!=true{return Ok(());}
        let terminal=matches!(state["phase"].as_str(),Some("complete"|"cancelled"|"rejected"));
        let mut preserve=if terminal{BTreeSet::new()}else{state["proposalOriginals"].as_object().map(|rows|rows.keys().cloned().collect()).unwrap_or_default()};
        let mut next=BTreeSet::new();
        if state["phase"]=="acquisition"&&state["paused"]!=true&&state["requiredOriginalsPhase"]==CARRY_ONLY_ORIGINALS_PHASE{
            if let (Some(rows),Ok(now))=(state["requiredOriginals"].as_object(),current_corpus_time(self)){
                for key in rows.keys(){
                    b.charge(1,0)?;
                    let saved=state["capturedOriginals"].get(key).filter(|row|row.is_object())
                        .ok_or("E_INTEGRITY: adjacent original must already be in the signed capture roster")?;
                    if saved["expires"].as_u64().is_some_and(|expires|expires>now){
                        next.insert(key.to_owned());preserve.insert(key.to_owned());
                    }
                }
            }
        }
        let captured=state["capturedOriginals"].as_object_mut().ok_or("E_INTEGRITY: signed retiring capture roster")?;
        let mut remove=Vec::new();
        for(key,value)in captured.iter(){
            b.charge(1,0)?;
            let(namespace,revision,owner)=retiring_capture(key,value)?;
            if namespace==self.source.namespace()||self.registered_views.contains_key(namespace){
                return Err("E_PERMISSION: durable acquisition retirement is limited to private original captures".into());
            }
            let path=work.root.join(format!("source-{owner}.asterion"));
            if self.dependency_paths.get(namespace).is_some_and(|actual|actual!=&path){return Err("E_INTEGRITY: actual acquisition input path changed".into());}
            if let Some(reader)=self.dependencies.get(namespace){
                if self.dependency_paths.get(namespace)!=Some(&path)||reader.revision().to_string()!=revision||reader.manifest().manifest.profile.is_some(){
                    return Err("E_STALE: durable retirement cannot unregister another active acquisition dependency".into());
                }
                if Arc::strong_count(reader)>2{
                    return Err("E_PENDING: original capture still has an active reader".into());
                }
            }
            self.leases.lock().map_err(|_|"E_INTERNAL: original source lease registry")?.retire_private_source(namespace,revision)?;
            self.clips.lock().map_err(|_|"E_INTERNAL: original source clip registry")?.retain(|(_,_,owner,pin),_|owner!=namespace||pin!=revision);
            self.pinned_sources.remove(&(namespace.to_owned(),revision.to_owned()));self.dependencies.remove(namespace);self.dependency_paths.remove(namespace);
            Arc::make_mut(&mut self.trust).keys.remove(&owner);
            if !preserve.contains(key){
                match std::fs::symlink_metadata(&path){
                    Ok(metadata) if metadata.file_type().is_file()=>std::fs::remove_file(&path)?,
                    Ok(_)=>return Err("E_PERMISSION: original cache cleanup requires its regular private file".into()),
                    // A prior interrupted cleanup may already have removed it.
                    Err(error) if error.kind()==std::io::ErrorKind::NotFound=>{},
                    Err(error)=>return Err(error.into()),
                }
                remove.push(key.clone());
            }
        }
        operative::durable::sync_directory(&work.root)?;
        for key in remove{captured.remove(&key);}
        // A preserved package has no remaining live authority. Mark its
        // old lease unusable in the next signed state too, not only in the
        // in-process lease book. Binding a newly checked receipt resets this.
        for key in &next{captured.get_mut(key).ok_or("E_INTEGRITY: retained adjacent original disappeared")?["expires"]=json!(0);}
        // Save the cleared marker in the next normal signed transition. Until
        // then the previous pointer conservatively permits repeating cleanup,
        // not rebuilding the phase or skipping an original read.
        state["originalWindowRelease"]=json!(false);Ok(())
    }
}

#[cfg(test)]
mod future_source_and_recovery_cases{
    use super::*;

    #[test]fn signed_index_status_does_not_depend_on_retaining_the_page_array()->Result<()>{
        let declared=json!({"source":{"snapshotRevision":"status-fixture"}});
        let mut state=json!({"schema":"asterion.nexus-acquisition-index-state/1",
            "identity":{"source":declared["source"]},"count":130,"pageSize":1,"nextOrdinal":130,"complete":true,
            "pages":(0..130).map(|value|format!("{value:064x}")).collect::<Vec<_>>()});
        let digest=with_index_payload(&mut state,|value|operative::digest("native-nexus-corpus-index",value))?;
        let expected=index_status_receipt("fixture",&declared,&state,Some(digest.clone()));
        state["pages"]=Value::Null;
        let actual=index_status_receipt("fixture",&declared,&state,Some(digest));
        assert_eq!(actual,expected);
        assert!(actual.get("pages").is_none());
        Ok(())
    }

    #[test]fn sealed_index_projection_keeps_the_same_digest_and_restores_the_original_roster()->Result<()>{
        let pages=(0..1024).map(|i|format!("{i:064x}")).collect::<Vec<_>>();
        let mut state=json!({"schema":"asterion.nexus-acquisition-index-state/1",
            "identity":{"source":{"path":"canonical-index-fixture/é"}},"count":1024,
            "pageSize":1,"pages":pages,"complete":true,"nextOrdinal":1024});
        let original=state.clone();
        let pointer=state["pages"][0].as_str().unwrap().as_ptr();
        let legacy=json!({"schema":"asterion.nexus-acquisition-index/1","identity":state["identity"],
            "count":state["count"],"pageSize":state["pageSize"],"pages":state["pages"],
            "complete":state["complete"],"claimsCanonicalTruth":false});
        let expected=operative::digest("native-nexus-corpus-index",&legacy)?;
        let actual=with_index_payload(&mut state,|payload|{
            assert_eq!(payload["pages"][0].as_str().unwrap().as_ptr(),pointer);
            assert_eq!(payload,&legacy);
            operative::digest_metered("native-nexus-corpus-index",payload,&mut |_|Ok(()))
        })?;
        assert_eq!(actual,expected);
        assert!(with_index_payload(&mut state,|_|->Result<()>{
            Err("E_FIXTURE: canonical digest interrupted".into())
        }).is_err());
        assert_eq!(state,original);
        assert_eq!(state["pages"][0].as_str().unwrap().as_ptr(),pointer);
        Ok(())
    }

    #[test]fn streamed_index_page_keeps_exact_bytes_and_immutable_retry()->Result<()>{
        let temporary=tempfile::tempdir()?;
        let configuration=json!({"journal":temporary.path(),"maximumStateBytes":1<<20,"maximumJournalBytes":8<<20});
        let work=Work::open(&configuration,"source-index-page-fixture",true)?;
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let page=json!({"schema":"asterion.nexus-acquisition-page/1","index":"source-index-page-fixture",
            "first":0,"rows":[{"ordinal":0,"asset":"é"}]});
        let bytes=operative::canonical(&page)?;
        let expected=operative::digest("native-nexus-corpus-page",&page)?;
        let target=work.root.join(format!("corpus-page-{expected}.json"));
        assert!(persist_index_page(&work,&page,bytes.len()as u64-1,&mut budget).is_err());
        assert!(!target.exists());
        let (digest,first)=persist_index_page(&work,&page,bytes.len()as u64,&mut budget)?;
        assert_eq!(digest,expected);
        assert_eq!(std::fs::read(&target)?,bytes);
        let (digest,retry)=persist_index_page(&work,&page,bytes.len()as u64,&mut budget)?;
        assert_eq!(digest,expected);
        let real=work.storage_footprint(&mut budget)?;
        let remaining=work.storage-real.bytes;
        // First installation counts the unique page; a no-clobber retry
        // does not add another row. Both admit exactly the same next growth.
        first.admit_stage(remaining,0)?;retry.admit_stage(remaining,0)?;
        assert!(first.admit_stage(remaining+1,0).is_err());
        assert!(retry.admit_stage(remaining+1,0).is_err());
        let mut changed=bytes;changed[0]^=1;crate::native_session::acquisition_storage::fixture_replace_immutable(&target,&changed)?;
        assert!(persist_index_page(&work,&page,changed.len()as u64,&mut budget).is_err());
        assert_eq!(std::fs::read(&target)?,changed);
        Ok(())
    }

    #[test]fn capture_inventory_retires_only_recognized_crash_staging_not_committed_links()->Result<()>{
        let temporary=tempfile::tempdir()?;
        let configuration=json!({"journal":temporary.path(),"maximumStateBytes":1<<20,"maximumJournalBytes":8<<20});
        let work=Work::open(&configuration,"source-recovery-fixture",true)?;
        let canonical=work.root.join("source-committed.asterion");
        let donor=temporary.path().join("donor-source.asterion");
        std::fs::write(&donor,b"committed original")?;
        std::fs::hard_link(&donor,&canonical)?;
        let legacy=work.root.join("source-pending-aB123x");
        std::fs::hard_link(&canonical,&legacy)?;
        let interrupted=work.root.join("source-pending-aB09xY12cD34Ef56Gh78Ij90");
        std::fs::write(&interrupted,b"partial private writer")?;
        let unrecognized=work.root.join("source-pending-not-ours");
        std::fs::write(&unrecognized,b"keep")?;
        let signed=work.root.join("state-protected.json");
        std::fs::write(&signed,b"signed fixture bytes")?;
        let cancelled=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancelled);
        let proposed=original_capture_inventory(&work,&mut b)?;
        assert!(!legacy.exists()&&!interrupted.exists());
        assert_eq!(std::fs::read(&donor)?,b"committed original");
        assert_eq!(std::fs::read(&canonical)?,b"committed original");
        assert_eq!(std::fs::read(&unrecognized)?,b"keep");
        assert_eq!(std::fs::read(&signed)?,b"signed fixture bytes");
        assert_eq!(proposed,(22,42));
        assert_eq!(original_capture_inventory(&work,&mut b)?,proposed);
        #[cfg(unix)]{
            let symlink=work.root.join("source-pending-SyM123");
            std::os::unix::fs::symlink(&canonical,&symlink)?;
            assert!(original_capture_inventory(&work,&mut b).is_err());
            assert!(std::fs::symlink_metadata(&symlink)?.file_type().is_symlink());
        }
        Ok(())
    }
    #[test]fn retirement_cannot_use_another_capture_key_or_object_namespace(){
        let owner=NamespaceId::mint().unwrap();
        let other=NamespaceId::mint().unwrap();
        let object=SemanticId::mint(owner).unwrap().to_string();
        let metadata=SemanticId::mint(owner).unwrap().to_string();
        let mut row=json!({"key":"capture","handle":{"namespace":owner.to_string(),"revision":"ab".repeat(32),"object":object},
            "nativeIdentity":{"namespace":owner.to_string(),"object":object,"metadata":metadata},"metadataObject":metadata});
        assert!(retiring_capture("capture",&row).is_ok());
        assert!(retiring_capture("other",&row).is_err());
        row["handle"]["namespace"]=json!(other.to_string());
        assert!(retiring_capture("capture",&row).is_err());
    }
    #[test]fn two_typed_stages_share_one_count_without_collapsing_their_independent_cursors(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let recipe=json!({"steps":8,"stepsPerCheckpoint":2,"stages":[
            {"name":"colour","corpus":"authorised-stills","weight":1},
            {"name":"depth","corpus":"authorised-stills","weight":1}]});
        let mut reads=Vec::new();
        let(counts,corpora)=curriculum_bank_counts(&recipe,|name,_|{
            reads.push(name.to_owned());Ok(9)
        },&mut b).unwrap();
        assert_eq!(reads,["authorised-stills"]);
        assert_eq!(corpora["colour"],"authorised-stills");assert_eq!(corpora["depth"],"authorised-stills");
        let checkpoint=json!({"step":2,"cursors":{"colour":4,"depth":8}});
        assert_eq!(expected_window(&recipe,&checkpoint,&counts).unwrap(),vec![("colour".into(),4),("depth".into(),8)]);
    }
    #[test]fn shared_index_original_cannot_retarget_another_jobs_live_registry(){
        let first=std::path::Path::new("one/source-shared.asterion");
        let other=std::path::Path::new("two/source-shared.asterion");
        assert!(admit_nexus_capture_path(None,first).is_ok());
        assert!(admit_nexus_capture_path(Some(first),first).is_ok());
        assert!(admit_nexus_capture_path(Some(first),other).unwrap_err().to_string().contains("isolated native session"));
        // The second job may bind after cleanup or with a separate registry.
        assert!(admit_nexus_capture_path(None,other).is_ok());
    }
    #[test]fn sibling_capture_reuses_only_the_exact_authenticated_occurrence(){
        let ns=NamespaceId::mint().unwrap();
        let original=SemanticId::mint(ns).unwrap().to_string();
        let metadata=SemanticId::mint(ns).unwrap().to_string();
        let owner=ns.to_string();let revision="ba".repeat(32);
        let identity=json!({"namespace":owner,"object":original,"metadata":metadata});
        let occurrence=json!({"key":"same-key","pin":{"originalSha256":"a".repeat(64),"originalBytes":1000},
            "nativeIdentity":identity,"transportPurpose":"library_read","rightsReceipt":"donor"});
        let mut donor=json!({"schema":"asterion.native-corpus-acquisition/1","id":"E01",
            "owner":"creator","baseline":"creator-revision","scope":"opening","proposalOriginals":{"same-key":occurrence},
            "capturedOriginals":{"same-key":{"key":"same-key","pin":occurrence["pin"],"nativeIdentity":identity,
            "handle":{"namespace":owner,"object":original,"revision":revision},"metadataObject":metadata,"expires":50}}});
        let receiver=json!({"id":"E07","owner":"creator","baseline":"creator-revision","scope":"opening"});
        let mut selection=occurrence.clone();selection["rightsReceipt"]=json!("receiver");
        assert_eq!(sibling_capture(&donor,&receiver,"E01","same-key",&selection,49).unwrap().unwrap().1,revision);
        assert!(sibling_capture(&donor,&receiver,"E01","same-key",&selection,50).unwrap().is_none());
        let mut other=receiver.clone();other["scope"]=json!("other-grant");
        assert!(sibling_capture(&donor,&other,"E01","same-key",&selection,49).unwrap().is_none());
        selection["pin"]["originalSha256"]=json!("b".repeat(64));
        assert!(sibling_capture(&donor,&receiver,"E01","same-key",&selection,49).unwrap().is_none());
        donor["proposalOriginals"]=json!({});
        assert!(sibling_capture(&donor,&receiver,"E01","same-key",&occurrence,49).unwrap().is_none());
    }
    #[test]fn adjacent_window_reuses_only_exact_live_originals_under_a_repeated_occurrence(){
        let one=json!({"pin":{"originalSha256":"aa"},"nativeIdentity":{"namespace":"one"},
            "corpus":"A","ordinal":2,"occurrences":[{"corpus":"A","ordinal":2},{"corpus":"B","ordinal":9}]});
        let required=json!({"key":one});
        let mut saved=json!({"key":{"key":"key","pin":one["pin"],"nativeIdentity":one["nativeIdentity"],"expires":50}});
        let next=BTreeMap::from([("B",BTreeSet::from([9]))]);
        let rows=required.as_object().unwrap();
        assert_eq!(exact_adjacent_overlap(rows,&saved,&next,49),BTreeSet::from(["key".to_owned()]));
        assert!(exact_adjacent_overlap(rows,&saved,&next,50).is_empty());
        assert!(exact_adjacent_overlap(rows,&saved,&BTreeMap::from([("C",BTreeSet::from([9]))]),49).is_empty());
        saved["key"]["nativeIdentity"]["namespace"]=json!("retargeted");
        assert!(exact_adjacent_overlap(rows,&saved,&next,49).is_empty());
        let mut limited=required.clone();
        limited["key"]["pin"]["memoryRights"]=json!({"remember":false});
        saved["key"]["pin"]=limited["key"]["pin"].clone();
        saved["key"]["nativeIdentity"]=one["nativeIdentity"].clone();
        assert!(exact_adjacent_overlap(limited.as_object().unwrap(),&saved,&next,49).is_empty());
    }
    #[test]fn capture_retirement_intent_does_not_remove_inputs_from_the_signed_checkpoint(){
        let mut state=json!({"phase":"acquisition","capturedOriginals":{"proposal":{"handle":{}},"other":{"handle":{}}},
            "requiredOriginals":{"proposal":{"pin":{"originalSha256":"ab".repeat(32)}}}});
        stage_window_release(&mut state,"proposal").unwrap();
        assert_eq!(state["originalWindowRelease"],true);
        assert_eq!(state["proposalOriginals"],state["requiredOriginals"]);
        assert_eq!(state["capturedOriginals"].as_object().unwrap().len(),2);
        // A terminal transition still retains the complete cleanup roster in
        // the signed snapshot; retirement after reopening does not re-run the
        // previous acquisition phase.
        state["requiredOriginalsPhase"]=json!(CARRY_ONLY_ORIGINALS_PHASE);
        state["capturedOriginals"]["other"]["expires"]=json!(0);
        state["phase"]=json!("cancelled");
        stage_window_release(&mut state,"cancel").unwrap();
        assert!(state["requiredOriginalsPhase"].is_null());
        assert_eq!(state["originalWindowRelease"],true);
        assert_eq!(state["capturedOriginals"].as_object().unwrap().len(),2);
    }
    #[test]fn cached_metadata_page_requires_exact_original_bytes_index_pin_first_and_extent()->Result<()>{
        let dir=tempfile::tempdir()?;
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let mut page=json!({"schema":"asterion.nexus-acquisition-page/1","index":"pinned","first":4,"rows":[{"ordinal":4}]});
        let digest=operative::digest("native-nexus-corpus-page",&page)?;
        let file=dir.path().join(format!("corpus-page-{digest}.json"));
        let canonical=operative::canonical(&page)?;
        std::fs::write(&file,&canonical)?;
        let before=budget.read_bytes;
        let (reopened,held)=read_index_page(dir.path(),&digest,1<<20,&json!("pinned"),4,5,4,&mut budget)?;
        assert_eq!(reopened,page);assert!(held>0);
        assert_eq!(budget.read_bytes-before,u64::try_from(canonical.len())?);
        assert!(read_index_page(dir.path(),&digest,1<<20,&json!("other"),4,5,4,&mut budget).is_err());
        assert!(read_index_page(dir.path(),&digest,1<<20,&json!("pinned"),4,6,4,&mut budget).is_err());
        page["rows"][0]["ordinal"]=json!(7);
        let corrupt=operative::canonical(&page)?;
        assert_eq!(corrupt.len(),canonical.len());
        std::fs::write(&file,&corrupt)?;
        assert!(read_index_page(dir.path(),&digest,1<<20,&json!("pinned"),4,5,4,&mut budget)
            .unwrap_err().to_string().contains("immutable journal content changed"));
        std::fs::remove_file(&file)?;std::fs::create_dir(&file)?;
        assert!(read_index_page(dir.path(),&digest,1<<20,&json!("pinned"),4,5,4,&mut budget)
            .unwrap_err().to_string().contains("metadata page file kind"));
        Ok(())
    }
    fn declared()->Value{json!({"kind":"nexus-snapshot","source":{"contract":"asterion.nexus-corpus/1","sourceKind":"NEXUS","claimsCanonicalTruth":false,
        "providerPackage":"org.asterion.test.nexus","providerSigner":"0000000000000000000000000000000000000000000000000000000000000000","snapshotId":"held-out-fixture","snapshotRevision":"fixture-revision","taxonomyRevision":"fixture-taxonomy","canonicalAuthority":"fixture-core","authorityEpoch":"fixture-epoch","queryDigest":"1111111111111111111111111111111111111111111111111111111111111111","assetCount":1},
        "count":1,"pageSize":1,"sourceChunkBytes":4096,"rightsReceipt":"independent-fixture-rights","purposes":["train_owned_candidate"],"preparations":[{"source":"original","operation":"owned-fixture-preparation","selection":{},"fields":{"value":"/value"}},{"source":"metadata","operation":"owned-fixture-record","selection":{},"fields":{"metadata":"/native"}}]})}
    fn asset()->Value{json!({"assetId":"actual-fixture-asset","assetRevision":"actual-fixture-media-revision","metadataRevision":"actual-fixture-metadata-revision","originalSha256":"2222222222222222222222222222222222222222222222222222222222222222","originalBytes":17,"mime":"image/png","metadata":{"native_name":"fixture"},
        "canonicalAssociations":[{"canonicalNamespace":"CH","canonicalId":"CH000017"},{"canonicalNamespace":"SE","canonicalId":"SE0017"}],"observations":[{"scope":"image","visible":true}],"ratings":[],"corrections":[],"sourceGroups":["fixture-source-group"]})}
    #[test]fn admitted_native_metadata_projection_keeps_exact_authority_and_bounds_copies()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,memory_bytes:16<<20,..Limits::default()},&cancel);
        let declared=declared();let mut source=asset();
        source["metadata"]["long"]=json!("é".repeat(12_000));
        source["provenance"]=json!({"note":"other evidence"});
        source["memoryRights"]=json!({"allowed":["read"]});
        let cap=b.limits.memory_bytes;
        let (retained,_)=row_projection_extent(&declared,&source,cap,&mut b)?;
        let projection=page_projection_extent(&declared,std::slice::from_ref(&source),cap,&mut b)?;
        assert!(projection>retained);
        assert!(page_projection_extent(&declared,std::slice::from_ref(&source),projection-1,&mut b).is_err());
        let sample=build_row(&declared,&source,0,&mut b)?;
        assert!(crate::native_program::value_bytes(&sample,retained,0)?<=retained);
        let native=&sample["sources"]["original"];
        assert_eq!(native["pin"]["metadata"],source["metadata"]);
        assert_eq!(native["key"],operative::digest("native-nexus-original-identity",
            &json!({"nativeIdentity":native["nativeIdentity"],"pin":native["pin"]}))?);
        assert_eq!(sample["sources"]["metadata"]["pin"],native["pin"]);
        assert_eq!(sample["provenance"]["nexusOriginal"],native["pin"]);
        let previous=observed_selection_seed();
        let original_format=format!("ASTERION/observed-selection/1:{}:{}:{}:{}:{}",previous,
            source["assetRevision"].as_str().unwrap(),source["metadataRevision"].as_str().unwrap(),
            source["originalSha256"].as_str().unwrap(),source["assetId"].as_str().unwrap());
        source["assetRevision"]=json!("1".repeat(64));source["metadataRevision"]=json!("3".repeat(64));
        use sha2::{Digest,Sha256};
        let expected=format!("ASTERION/observed-selection/1:{}:{}:{}:{}:{}",previous,
            source["assetRevision"].as_str().unwrap(),source["metadataRevision"].as_str().unwrap(),
            source["originalSha256"].as_str().unwrap(),source["assetId"].as_str().unwrap());
        assert_ne!(expected,original_format);
        assert_eq!(observed_selection_step(&previous,&source,&mut b)?,format!("{:x}",Sha256::digest(expected.as_bytes())));
        Ok(())
    }
    #[test]fn mixed_snapshot_indexes_each_exact_original_with_only_its_pinned_recipe(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let mut mixed=declared();
        mixed["count"]=json!(2);mixed["source"]["assetCount"]=json!(2);
        mixed.as_object_mut().unwrap().remove("preparations");
        mixed["mimePreparations"]=json!({
            "image/png":[{"source":"original","operation":"prepare-image","selection":{},"fields":{"value":"/pixels"}},
                {"source":"metadata","operation":"prepare-metadata","selection":{},"fields":{"context":"/native"}}],
            "text/plain":[{"source":"original","operation":"prepare-text","selection":{},"fields":{"value":"/tokens","context":"/documentContext"}}]});
        let configuration=json!({"corpora":{"mixed":mixed}});
        let mixed=declaration(&configuration,"mixed").unwrap();
        validate_mime_preparations(mixed,&mut b).unwrap();
        let image=row(mixed,&asset(),0).unwrap();
        let mut document=asset();
        document["assetId"]=json!("distinct-text-asset");
        document["originalSha256"]=json!("33".repeat(32));
        document["mime"]=json!("text/plain");
        let text=row(mixed,&document,1).unwrap();
        assert_eq!(image["preparations"][0]["operation"],"prepare-image");
        assert_eq!(text["preparations"][0]["operation"],"prepare-text");
        assert_eq!(image["sources"]["metadata"]["pin"],image["sources"]["original"]["pin"]);
        assert_eq!(image["preparations"].as_array().unwrap().len(),2);
        assert_eq!(text["preparations"].as_array().unwrap().len(),1);
        assert_eq!(text["sources"]["original"]["pin"]["assetId"],document["assetId"]);
        assert_eq!(text["sources"]["original"]["sha256"],document["originalSha256"]);
        assert!(text["sources"].get("metadata").is_none());
        assert_eq!(text["ordinal"],1);
        assert_eq!(index_identity(&declared()).unwrap()["preparations"],declared()["preparations"]);
        assert!(index_identity(mixed).unwrap().get("preparations").is_none());
        let mut changed=mixed.clone();
        changed["mimePreparations"]["text/plain"][0]["operation"]=json!("different-text-mechanism");
        assert_ne!(index_job(&changed).unwrap(),index_job(mixed).unwrap());
        document["mime"]=json!("text/html");
        assert!(row(mixed,&document,1).is_err());
        let mut mismatched=mixed.clone();
        mismatched["mimePreparations"]["text/plain"][0]["fields"]=json!({"different":"/tokens"});
        assert!(validate_mime_preparations(&mismatched,&mut b).is_err());
        let mut wildcard=mixed.clone();
        wildcard["mimePreparations"]["image/*"]=mixed["mimePreparations"]["image/png"].clone();
        assert!(validate_mime_preparations(&wildcard,&mut b).is_err());
        let mut ambiguous=mixed.clone();
        ambiguous["preparations"]=declared()["preparations"].clone();
        assert!(declaration(&json!({"corpora":{"ambiguous":ambiguous}}),"ambiguous").is_err());
    }
    #[test]fn repeated_required_original_retains_both_windows_but_rejects_rebinding(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let sample=row(&declared(),&asset(),0).unwrap();
        let source=&sample["sources"]["original"];
        let key=source["key"].as_str().unwrap();
        let a=json!({"key":key,"corpus":"capture-a","ordinal":4,"pin":source["pin"],"nativeIdentity":source["nativeIdentity"],
            "purpose":"train_owned_candidate","transportPurpose":"original-fixture","rightsReceipt":"fixed-grant"});
        let mut later=a.clone();later["corpus"]=json!("capture-b");later["ordinal"]=json!(7);
        let mut window=serde_json::Map::new();add_original_requirement(&mut window,key,a.clone(),&mut b).unwrap();
        add_original_requirement(&mut window,key,later.clone(),&mut b).unwrap();
        add_original_requirement(&mut window,key,later.clone(),&mut b).unwrap();
        assert_eq!(window.len(),1);
        assert_eq!(window[key]["occurrences"],json!([{"corpus":"capture-a","ordinal":4},{"corpus":"capture-b","ordinal":7}]));
        for field in ["pin","nativeIdentity","purpose","transportPurpose","rightsReceipt"]{
            let mut foreign=later.clone();foreign[field]=json!("changed");
            assert!(add_original_requirement(&mut window,key,foreign,&mut b).is_err());
        }
        assert_eq!(window[key]["pin"],a["pin"]);
    }
    #[test]fn renewed_shared_original_never_inherits_a_live_grant_for_an_expired_alias(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:100,depth:32},&cancel);
        let mut grant=declared();grant["notBefore"]=json!(0);grant["expires"]=json!(100);
        let mut configuration=json!({"corpora":{"a":grant,"b":grant}});
        let required=json!({"corpus":"a","ordinal":0,"transportPurpose":"train_owned_candidate",
            "rightsReceipt":grant["rightsReceipt"],"occurrences":[{"corpus":"a","ordinal":0},{"corpus":"b","ordinal":0}]});
        assert_eq!(admit_live_original_occurrences(&configuration,&required,20,&mut b).unwrap(),"train_owned_candidate");
        configuration["corpora"]["b"]["expires"]=json!(20);
        assert!(admit_live_original_occurrences(&configuration,&required,20,&mut b).is_err());
        configuration["corpora"]["b"]=grant;
        configuration["corpora"]["b"]["rightsReceipt"]=json!("different-owner-grant");
        assert!(admit_live_original_occurrences(&configuration,&required,20,&mut b).is_err());
    }
    #[test]fn renewable_grant_fields_do_not_change_actual_native_source_identity(){
        let declaration=declared();let pin=asset_receipt(&declaration["source"],&asset()).unwrap();let mut original=pin.clone();original["expiresAtEpochMs"]=json!(1000);original["grant"]=json!("first-grant");original["uri"]=json!("content://fixture/first");
        let mut renewed=original.clone();renewed["expiresAtEpochMs"]=json!(2000);renewed["grant"]=json!("renewed-grant");renewed["uri"]=json!("content://fixture/renewed");
        assert_eq!(crate::native_session::input::immutable_nexus_receipt(&original).unwrap(),crate::native_session::input::immutable_nexus_receipt(&renewed).unwrap());
        renewed["metadataRevision"]=json!("different-correction-revision");assert_ne!(crate::native_session::input::immutable_nexus_receipt(&original).unwrap(),crate::native_session::input::immutable_nexus_receipt(&renewed).unwrap());
        assert_eq!(pin["canonicalAssociations"][0]["canonicalId"],"CH000017");assert_eq!(pin["observations"][0]["scope"],"image");
    }
    #[test]fn exact_experience_rights_and_work_groups_survive_original_handoff(){
        let declared=declared();let mut original=asset();
        original["provenance"]=json!({"sourceWork":"actual-recording-or-work","ownerCorrectionRevision":"correction-7"});
        original["groups"]=json!(["actual-character-group","actual-recording-or-work"]);
        original["memoryRights"]=json!({"remember":true,"learn":false,"rightsReceipt":"actual-experience-grant"});
        let sample=row(&declared,&original,0).unwrap();let source=&sample["sources"]["original"];
        assert_eq!(sample["groups"],original["groups"]);assert_eq!(sample["memoryRights"],original["memoryRights"]);
        assert_eq!(source["provenance"]["sourceWork"],original["provenance"]["sourceWork"]);
        let pin=crate::native_session::input::immutable_nexus_receipt(&source["pin"]).unwrap();
        assert_eq!(pin["memoryRights"]["learn"],false);assert_eq!(pin["provenance"],original["provenance"]);
        let mut changed=source["pin"].clone();changed["memoryRights"]["learn"]=json!(true);
        assert_ne!(pin,crate::native_session::input::immutable_nexus_receipt(&changed).unwrap());
        let missing=row(&declared,&asset(),1).unwrap();assert!(missing.get("memoryRights").is_none());
    }
    #[test]fn original_window_binding_rejects_retargeting_and_keeps_real_metadata_paired(){
        let declared=declared();let sample=row(&declared,&asset(),0).unwrap();let source=&sample["sources"]["original"];let key=source["key"].as_str().unwrap();let identity=&source["nativeIdentity"];
        let capture=json!({"pin":source["pin"],"nativeIdentity":identity,"handle":{"namespace":identity["namespace"],"revision":"pinned-native-revision","object":identity["object"],"lease":"actual-current-grant","generation":7},"metadataObject":identity["metadata"],"metadataDigest":"observed-metadata-digest"});
        let mut configuration=json!({"nexusRuntimeSources":{}});configuration["nexusRuntimeSources"][key]=capture;
        let resolved=resolved_sample(&sample,&configuration).unwrap();assert_eq!(resolved["sources"]["original"]["kind"],"original-media");assert_eq!(resolved["sources"]["metadata"]["kind"],"native-record");
        assert_eq!(resolved["sources"]["metadata"]["resource"]["object"],identity["metadata"]);assert_eq!(resolved["sources"]["original"]["resource"]["lease"],"actual-current-grant");
        configuration["nexusRuntimeSources"][key]["pin"]["assetRevision"]=json!("another-source-revision");assert!(resolved_sample(&sample,&configuration).is_err());
    }
    #[test]fn exact_source_cursor_and_uuid_binding_survive_signed_journal_recovery(){
        let temporary=tempfile::tempdir().unwrap();let configuration=json!({"journal":temporary.path(),"maximumStateBytes":1<<20,"maximumJournalBytes":8<<20});
        let owner=NamespaceId::mint().unwrap();let key=ed25519_dalek::SigningKey::from_bytes(&[31;32]);let mut trust=TrustedKeys::default();trust.keys.entry(owner).or_default().insert(key.verifying_key().to_bytes());
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:100_000_000,read_bytes:8<<20,output_bytes:8<<20,memory_bytes:64<<20,branches:1000,depth:64},&cancel);
        let sample=row(&declared(),&asset(),0).unwrap();let mut state=json!({"id":"durable-fixture","owner":owner.to_string(),"baseline":"exact-producer-fixture-revision","sequence":0,"nextOrdinal":1,"sample":sample});
        {let work=Work::open(&configuration,"durable-fixture",true).unwrap();work.save(&mut state,&key,&configuration,&mut b).unwrap();}
        {let work=Work::open(&configuration,"durable-fixture",false).unwrap();let restored=work.load(&owner.to_string(),&trust,&mut b).unwrap().unwrap();assert_eq!(restored["sample"],sample);assert_eq!(restored["nextOrdinal"],1);}
        let root=temporary.path().join("durable-fixture");let pointer:Value=serde_json::from_slice(&std::fs::read(root.join("CURRENT")).unwrap()).unwrap();let path=root.join(format!("state-{}.json",pointer["state"].as_str().unwrap()));
        let mut forged:Value=serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();forged["body"]["sample"]["sources"]["original"]["pin"]["snapshotRevision"]=json!("retargeted");crate::native_session::acquisition_storage::fixture_replace_immutable(&path,&serde_json::to_vec(&forged).unwrap()).unwrap();
        let work=Work::open(&configuration,"durable-fixture",false).unwrap();assert!(work.load(&owner.to_string(),&trust,&mut b).is_err());
    }
}
