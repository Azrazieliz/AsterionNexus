//! Actual selected-original capture inside one host invocation's complete
//! resource grant. The temporary file is immutable, independent evidence;
//! retaining it does not assert canonical facts or acquire a model.
use super::*;
use ed25519_dalek::Signer;
use sha2::{Digest as HashDigest,Sha256};
use neutral::identity::{Genesis,RevisionManifest};

pub(super) const NEXUS_SOURCE_PENDING_PREFIX:&str="source-pending-";
pub(super) const NEXUS_SOURCE_PENDING_RANDOM:usize=24;

/// A host-authorized acquisition window allocates these native identities once
/// in its signed metadata index. They are internal UUIDs, never canonical IDs.
pub(super) struct Capture {
    pub namespace:NamespaceId,pub object:SemanticId,pub metadata:SemanticId,pub path:PathBuf,
    pub chunk_bytes:u64,pub maximum_file_bytes:u64,pub maximum_work:u64,pub expected_revision:Option<String>,
}

// The charge includes one byte of allowance for observing EOF. Reopening an
// authenticated retained package instead meters the package reads it actually
// performs and must not require this separate incoming-payload allowance.
fn admit_original_payload_read(expected:u64,budget:&Budget<'_>)->Result<()> {
    if expected.checked_add(1).is_none_or(|bytes|bytes>budget.limits.read_bytes.saturating_sub(budget.read_bytes)){
        return Err("E_RESOURCE_EXHAUSTED: selected original payload and EOF read grant".into());
    }
    Ok(())
}

#[cfg(test)]
mod future_original_authority_tests{
    use super::*;
    #[test]fn full_original_payload_admits_exact_bytes_and_the_final_eof_probe(){
        let cancel=AtomicBool::new(false);
        let mut limits=operative::Limits::default();limits.read_bytes=1001;
        let mut budget=Budget::new(limits,&cancel);
        assert!(admit_original_payload_read(1000,&budget).is_ok());
        assert!(admit_original_payload_read(1001,&budget).is_err());
        assert!(admit_original_payload_read(u64::MAX,&budget).is_err());
        budget.charge(0,1).unwrap();
        assert!(admit_original_payload_read(1000,&budget).is_err());
    }
    #[test]fn connected_media_mime_aliases_preserve_exact_original_source_receipts()->Result<()>{
        let mut receipt=json!({"contract":"asterion.nexus-corpus/1","sourceKind":"NEXUS","claimsCanonicalTruth":false,
            "originalBytes":18,"originalSha256":"a".repeat(64),"assetId":"original","assetRevision":"asset-r1",
            "metadataRevision":"metadata-r1","providerPackage":"provider","snapshotId":"snapshot",
            "snapshotRevision":"snapshot-r1","taxonomyRevision":"taxonomy-r1","purpose":"library_read",
            "providerSigner":"b".repeat(64),"canonicalAssociations":[],"observations":[],"ratings":[],
            "corrections":[],"sourceGroups":["original-cohort"],"metadata":{},"expiresAtEpochMs":u64::MAX});
        for mime in ["image/bmp","image/x-ms-bmp","video/quicktime","video/x-ivf",
            "application/x-ugoira","audio/x-wav","audio/mp4"]{
            assert!(admitted_input_mime(mime),"{mime}");
            receipt["mime"]=json!(mime);
            let request=json!({"sourceReceipt":receipt.clone(),"expectedSha256":"a".repeat(64)});
            assert_eq!(original_receipt(&request,18,mime)?.unwrap()["mime"],mime);
            assert!(original_receipt(&request,18,"application/octet-stream").is_err());
        }
        for mime in ["image/unknown","video/*","audio/unsupported","application/x-executable",
            "image/bmp; charset=utf-8"]{assert!(!admitted_input_mime(mime),"{mime}");}
        Ok(())
    }
    #[test]fn cached_bytes_do_not_extend_an_expired_original_grant(){assert!(original_live(Some(&json!({"expiresAtEpochMs":0}))).is_err());}
    #[test]fn original_receipt_cannot_change_its_expected_byte_identity(){
        let query=json!({"expectedSha256":"expected-fixture-byte-identity","sourceReceipt":{"contract":"asterion.nexus-corpus/1","sourceKind":"NEXUS","claimsCanonicalTruth":false,"originalBytes":18,"mime":"image/png","originalSha256":"other"}});
        assert!(original_receipt(&query,17,"image/png").is_err());
    }
}
pub(super) fn immutable_nexus_receipt(receipt:&Value)->Result<Value>{
    let mut pin=serde_json::Map::new();for name in ["contract","sourceKind","providerPackage","providerSigner","snapshotId","snapshotRevision","taxonomyRevision","assetId","assetRevision","metadataRevision","originalSha256","originalBytes","mime","metadata","canonicalAssociations","observations","ratings","corrections","sourceGroups","claimsCanonicalTruth"]{
        pin.insert(name.to_owned(),receipt.get(name).ok_or_else(||format!("E_INTEGRITY: original provenance missing {name}"))?.clone());
    }
    for name in ["provenance","groups","memoryRights"]{if let Some(value)=receipt.get(name){
        if (name=="groups"&&!value.is_array())||(name!="groups"&&!value.is_object()){return Err("E_TYPE: exact optional original experience lineage".into());}
        pin.insert(name.to_owned(),value.clone());
    }}Ok(Value::Object(pin))
}
pub(super) fn immutable_web_receipt(receipt:&Value)->Result<Value>{
    if receipt["contract"]!="asterion.web-original/1"||!matches!(receipt["sourceKind"].as_str(),Some("HTTPS-MEDIAWIKI"|"HTTPS-PINNED"))||receipt["claimsCanonicalTruth"]!=false{return Err("E_AUTHORITY: exact authorized web original receipt".into());}
    let mut pin=serde_json::Map::new();
    for field in ["contract","sourceKind","providerId","api","assetId","assetRevision","originalBytes","mime","locator","sourceGroups","metadata","claimsCanonicalTruth","originalSha256"]{
        pin.insert(field.to_owned(),receipt.get(field).ok_or_else(||format!("E_INTEGRITY: web original provenance missing {field}"))?.clone());
    }
    let field=if receipt["sourceKind"]=="HTTPS-PINNED"{
        decode_hex::<32>(operative::field(receipt,"remoteSha256")?)?;"remoteSha256"
    }else{
        decode_hex::<20>(operative::field(receipt,"remoteSha1")?)?;"remoteSha1"
    };
    pin.insert(field.to_owned(),receipt[field].clone());
    decode_hex::<32>(operative::field(receipt,"originalSha256")?)?;
    Ok(Value::Object(pin))
}
/// Exact textual bytes. These representations are consumed as their original
/// UTF-8 scalar stream, never stripped, normalized or converted into invented
/// source offsets. More elaborate binary document decoders remain distinct.
pub(super) fn research_text_mime(mime:&str)->bool{
    matches!(mime,"text/plain"|"text/markdown"|"text/csv"|"text/tab-separated-values"|"application/json"|"application/x-ndjson"|"text/html"|"application/xhtml+xml"|"application/xml"|"text/xml")
}
// Preserve the provider's exact MIME across capture and later immutable
// readback. The additional spellings below already have connected bounded
// image, audio or packet-video readers; admission never normalizes to a
// different media type or substitutes for the downstream byte/codec checks.
fn admitted_input_mime(mime:&str)->bool{
    matches!(mime,
        "image/png"|"image/apng"|"image/jpeg"|"image/webp"|"image/gif"|"image/tiff"|
        "image/bmp"|"image/x-ms-bmp"|"model/gltf-binary"|
        "audio/wav"|"audio/x-wav"|"audio/wave"|"audio/vnd.wave"|
        "audio/flac"|"audio/x-flac"|"audio/ogg"|"application/ogg"|"audio/vorbis"|
        "audio/mpeg"|"audio/mp3"|"audio/aac"|"audio/aacp"|"audio/mp4"|"audio/x-m4a"|"audio/m4a"|
        "video/mp4"|"video/quicktime"|"video/x-quicktime"|"application/mp4"|
        "video/webm"|"audio/webm"|"video/x-matroska"|"video/matroska"|
        "video/ivf"|"video/x-ivf"|"video/vp8"|"video/gif"|"video/apng"|
        "application/zip"|"application/x-zip-compressed"|"application/x-ugoira"|
        "application/ugoira"|"video/ugoira"|"application/pdf"|"application/octet-stream"|
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")||research_text_mime(mime)
}
pub(super) fn immutable_original_receipt(receipt:&Value)->Result<Value>{
    if receipt["contract"]=="asterion.web-original/1"{immutable_web_receipt(receipt)}else{immutable_nexus_receipt(receipt)}
}
pub(super) fn metadata_record(id:SemanticId,receipt:&Value)->Result<Value>{Ok(json!({"id":id.to_string(),"kind":"Object","type":"acquisition:source-metadata",
    "payload":{"schema":if receipt["contract"]=="asterion.web-original/1"{"asterion.web-source-metadata/1"}else{"asterion.nexus-source-metadata/1"},
        "source":immutable_original_receipt(receipt)?,"epistemic":"observed","claimsCanonicalTruth":false}}))}

fn same_source(before:&std::fs::Metadata,after:&std::fs::Metadata)->Result<bool>{
    if before.len()!=after.len()||before.modified()?!=after.modified()?{return Ok(false);}
    #[cfg(unix)]{
        use std::os::unix::fs::MetadataExt;
        if before.dev()!=after.dev()||before.ino()!=after.ino()||before.ctime()!=after.ctime()||before.ctime_nsec()!=after.ctime_nsec(){return Ok(false);}
    }
    Ok(true)
}

fn original_receipt(q:&Value,bytes:u64,mime:&str)->Result<Option<Value>>{
    let Some(receipt)=q.get("sourceReceipt")else{return Ok(None)};
    if receipt["contract"]=="asterion.web-original/1"{
        immutable_web_receipt(receipt)?;
        if receipt["sourceKind"]=="HTTPS-PINNED"&&receipt["remoteSha256"]!=receipt["originalSha256"]{return Err("E_INTEGRITY: actual independently pinned HTTPS digest differs".into());}
        if receipt["originalBytes"]!=bytes||receipt["mime"]!=mime||receipt["originalSha256"]!=q["expectedSha256"]||receipt["purpose"]!="research"||
            receipt["sourceGroups"].as_array().is_none_or(Vec::is_empty)||!receipt["metadata"].is_object(){return Err("E_INTEGRITY: exact acquired web original bytes, provenance and research rights required".into());}
        original_live(Some(receipt))?;return Ok(Some(receipt.clone()));
    }
    if receipt["contract"]!="asterion.nexus-corpus/1"||receipt["sourceKind"]!="NEXUS"||
        receipt["claimsCanonicalTruth"]!=false||receipt["originalBytes"]!=bytes||receipt["mime"]!=mime||
        receipt["originalSha256"]!=q["expectedSha256"]{
        return Err("E_INTEGRITY: exact Nexus original receipt and admitted bytes differ".into());
    }
    for field in ["assetId","assetRevision","metadataRevision","providerPackage","snapshotId","snapshotRevision","taxonomyRevision","purpose"]{
        let value=operative::field(receipt,field)?;
        if value.is_empty()||value.len()>8192{return Err("E_TYPE: bounded original source identity".into());}
    }
    decode_hex::<32>(operative::field(receipt,"providerSigner")?)?;
    decode_hex::<32>(operative::field(receipt,"originalSha256")?)?;
    for field in ["canonicalAssociations","observations","ratings","corrections","sourceGroups"]{
        if !receipt[field].is_array(){return Err("E_TYPE: separate canonical metadata and source observations required".into());}
    }
    if receipt["sourceGroups"].as_array().is_none_or(Vec::is_empty)||!receipt["metadata"].is_object(){
        return Err("E_EVIDENCE: original media lineage and metadata required".into());
    }
    original_live(Some(receipt))?;Ok(Some(receipt.clone()))
}
fn original_live(receipt:Option<&Value>)->Result<()>{
    if let Some(receipt)=receipt{
        let expiry=receipt["expiresAtEpochMs"].as_u64().ok_or("E_AUTHORITY: original grant expiry")?;
        let now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_millis();
        if now>=expiry as u128{return Err("E_REVOKED: Nexus original read grant expired during preparation".into());}
    }Ok(())
}

#[cfg(target_os="android")]
mod android_original_pipe{
    use super::*;
    use std::os::fd::AsRawFd;
    use std::os::unix::fs::OpenOptionsExt;

    pub(super) fn open(path:&Path)->Result<std::fs::File>{
        // Do not block opening an idle FIFO before stat can identify whether
        // this is the specific admitted Android original descriptor.
        Ok(std::fs::OpenOptions::new().read(true).custom_flags(libc::O_NONBLOCK).open(path)?)
    }

    pub(super) fn read(input:&mut std::fs::File,target:&mut [u8],receipt:&Value,budget:&mut Budget<'_>)->Result<usize>{
        if target.is_empty(){return Ok(0);}
        let mut fd=libc::pollfd{fd:input.as_raw_fd(),events:libc::POLLIN,revents:0};
        loop{
            original_live(Some(receipt))?;
            budget.charge(1,0)?;
            fd.revents=0;
            // poll observes a single stack value for at most 100 ms. The File
            // owns this nonblocking descriptor throughout the call.
            let ready=unsafe{libc::poll(&mut fd,1,100)};
            if ready<0{
                let error=std::io::Error::last_os_error();
                if error.kind()==std::io::ErrorKind::Interrupted{continue;}
                return Err(error.into());
            }
            if ready==0{continue;}
            if fd.revents&(libc::POLLERR|libc::POLLNVAL)!=0||fd.revents&(libc::POLLIN|libc::POLLHUP)==0{
                return Err("E_UNAVAILABLE: verified Nexus original pipe read failed".into());
            }
            budget.check()?;original_live(Some(receipt))?;
            match input.read(target){
                Ok(bytes)=>{budget.check()?;original_live(Some(receipt))?;return Ok(bytes);}
                Err(error) if matches!(error.kind(),std::io::ErrorKind::Interrupted|std::io::ErrorKind::WouldBlock)=>continue,
                Err(error)=>return Err(error.into()),
            }
        }
    }

    #[cfg(test)]
    mod future_fixtures{
        use super::*;
        use std::os::fd::FromRawFd;
        #[test]fn cancelled_capture_unblocks_an_idle_live_pipe(){
            let mut fds=[-1;2];
            assert_eq!(unsafe{libc::pipe2(fds.as_mut_ptr(),libc::O_CLOEXEC|libc::O_NONBLOCK)},0);
            let mut reader=unsafe{std::fs::File::from_raw_fd(fds[0])};
            let _writer=unsafe{std::fs::File::from_raw_fd(fds[1])};
            let cancel=AtomicBool::new(false);
            let expires=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as u64 + 2000;
            let receipt=json!({"expiresAtEpochMs":expires});
            std::thread::scope(|scope|{
                scope.spawn(||{
                    std::thread::sleep(std::time::Duration::from_millis(25));
                    cancel.store(true,std::sync::atomic::Ordering::Release);
                });
                let mut budget=Budget::new(Limits::default(),&cancel);
                let error=read(&mut reader,&mut [0],&receipt,&mut budget).unwrap_err();
                assert!(error.to_string().starts_with("E_CANCELLED:"));
            });
        }
    }
}

fn read_original(input:&mut std::fs::File,target:&mut [u8],receipt:Option<&Value>,sequential:bool,budget:&mut Budget<'_>)->Result<usize>{
    budget.check()?;original_live(receipt)?;
    if sequential{
        #[cfg(target_os="android")]
        {return android_original_pipe::read(input,target,receipt.ok_or("E_EVIDENCE: exact verified Nexus pipe receipt")?,budget);}
        #[cfg(not(target_os="android"))]
        {return Err("E_UNSUPPORTED: Android verified original pipe".into());}
    }
    Ok(input.read(target)?)
}

// The source owner signs two nondelegating leaves at private capture time.
// A shared, non-active parent accounts for the one original read allowance.
// It belongs to the inert original namespace, never E09 or a specialist.
fn research_reads(input:operative::leases::Lease,reader:&Value,object:&str)
    ->Result<(operative::leases::Lease,operative::leases::Lease,operative::leases::Lease)>{
    use operative::leases::{Lease,Selector};
    let recipient=operative::field(reader,"namespace")?;
    let revision=operative::field(reader,"revision")?;
    let operation=operative::field(reader,"operation")?;
    if recipient==input.caller||recipient==input.namespace||input.caller==input.namespace||
        input.parent.is_some()||input.delegate||input.issuer!=input.namespace||input.operations!=BTreeSet::from([String::from("query")])||
        !input.effects.is_empty()||!input.retention.contains("local"){
        return Err("E_PERMISSION: private research source cannot widen an existing capability".into());
    }
    input.select(object,"")?;
    let scope=operative::digest("native-research-original-reader",&json!({"origin":input,"object":object,
        "reader":recipient,"revision":revision,"operation":operation}))?;
    let parent=Lease{id:format!("research-shared:{scope}"),caller:input.namespace.clone(),
        delegate:true,..input.clone()};
    let owner=parent.attenuate(Lease{id:format!("research-owner:{scope}"),..input.clone()})?;
    let specialist=parent.attenuate(Lease{id:format!("research-reader:{scope}"),caller:recipient.into(),
        selectors:vec![Selector{object:object.into(),path:String::new()}],
        retention:BTreeSet::from(["local".into()]),..input})?;
    Ok((parent,owner,specialist))
}

#[cfg(test)]
mod research_reader_fixtures{
    use super::*;
    #[test]fn named_specialist_and_researcher_share_one_revocable_nonexporting_read_frontier(){
        use operative::leases::{Lease,LeaseBook,Selector};
        let input=Lease{id:"one-occurrence".into(),namespace:"original".into(),revision:"original-r".into(),
            issuer:"original".into(),caller:"creator".into(),purpose:"research".into(),operations:BTreeSet::from(["query".into()]),
            selectors:["media","metadata"].into_iter().map(|object|Selector{object:object.into(),path:String::new()}).collect(),
            effects:BTreeSet::new(),cost:12,not_before:10,expires:40,delegate:false,epoch:1,parent:None,
            retention:BTreeSet::from(["local".into(),"export".into()])};
        let reader=json!({"namespace":"perception","revision":"exact","operation":"inspect"});
        assert!(research_reads(input.clone(),&reader,"other").is_err());
        let(parent,owner,specialist)=research_reads(input,&reader,"media").unwrap();
        assert!(!owner.delegate&&!specialist.delegate&&!specialist.retention.contains("export"));
        assert!(specialist.select("metadata","").is_err());
        let mut book=LeaseBook::default();
        for lease in [&parent,&owner,&specialist]{
            book.admit(lease.clone(),&Value::Null,|body,_|operative::digest("lease-authority",body)).unwrap();
        }
        assert!(book.authorize(&specialist.id,"other","query",20).is_err());
        assert!(book.authorize(&specialist.id,"perception","invoke",20).is_err());
        book.reserve(&owner.id,"creator","query",20,7).unwrap();
        assert!(book.reserve(&specialist.id,"perception","query",20,6).is_err());
        book.reserve(&specialist.id,"perception","query",20,5).unwrap();
        assert!(book.authorize(&specialist.id,"perception","query",40).is_err());
        book.revoke(&parent.id,"original").unwrap();
        assert!(book.authorize(&owner.id,"creator","query",20).is_err());
        assert!(book.authorize(&specialist.id,"perception","query",20).is_err());
    }
}

impl NativeSession{
    pub(super) fn context_attachment_limit(&self)->u64{
        let explicit=self.task_runtime.as_ref().and_then(|host|host["contextAttachmentBytes"].as_u64()).unwrap_or(u64::MAX);
        explicit.min(self.host_limits.read_bytes/2).min(self.host_limits.output_bytes.saturating_sub(65536))
    }

    /// The host supplies a selected native file's bytes. This does not open
    /// another human workspace, replace the receiver, issue a lease, trust
    /// a key found in the upload, or copy any source into canonical storage.
    pub(super) fn context_attach_source(&mut self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        use std::io::Write;
        if self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            !matches!(self.source.reader.manifest().manifest.profile,Some(Profile::Executable(_)|Profile::Knowledge(2|5)))||
            q["expected"]!=self.source.revision(){
            return Err("E_PERMISSION: context attachment requires the exact trusted production workspace".into());
        }
        if q.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"method"|"path"|"expected"|"maximumBytes"|"sourceRevision"|"budget"))){
            return Err("E_PERMISSION: contextual file selection cannot provide trust roots, leases or owner signing authority".into());
        }
        let source_path=Path::new(operative::field(q,"path")?);
        let mut original=std::fs::File::open(source_path)?;let before=original.metadata()?;
        let maximum=q["maximumBytes"].as_u64().unwrap_or(u64::MAX).min(self.context_attachment_limit());
        let bytes=before.len();
        if !before.is_file()||bytes<neutral::container::HEADER_BYTES||bytes>maximum||
            bytes>b.limits.read_bytes.saturating_sub(b.read_bytes)||bytes>b.limits.output_bytes.saturating_sub(b.output_bytes){
            return Err("E_RESOURCE_EXHAUSTED: selected native file is outside the actual contextual byte grant".into());
        }
        // Capture the exact source now, so a later task can use the existing
        // durable source-input closure rather than depend on a mutable picker
        // URI or temporary HTTP upload. Stream in bounded blocks.
        let directory=tempfile::tempdir()?;let path=directory.path().join("context.asterion");
        let buffer_size=(self.available_memory()? / 64).min(65536).min(b.limits.memory_bytes/64);
        if buffer_size<4096{return Err("E_RESOURCE_EXHAUSTED: contextual source streaming window".into());}
        let buffer_memory=self.reserve_external(buffer_size+65536)?;
        let mut copy=std::fs::OpenOptions::new().create_new(true).write(true).open(&path)?;
        let mut block=vec![0u8;usize::try_from(buffer_size)?];let mut offset=0u64;
        input_store::retain_output(b,bytes)?;
        while offset<bytes{
            b.check()?;let n=usize::try_from((bytes-offset).min(buffer_size))?;
            b.charge((n as u64).div_ceil(16)+1,n as u64)?;original.read_exact(&mut block[..n])?;
            copy.write_all(&block[..n])?;offset=offset.checked_add(n as u64).ok_or("E_LIMIT: context source extent")?;
        }
        let mut extra=[0u8;1];b.charge(1,1)?;
        if original.read(&mut extra)?!=0||!same_source(&before,&original.metadata()?)?{
            return Err("E_CONFLICT: selected native context changed during capture".into());
        }
        copy.sync_all()?;drop(copy);drop(block);drop(original);drop(buffer_memory);
        let head=memory::open_reader(&path,None,false,&self.trust,self.resident_bytes()?,b)?;
        let owner=head.manifest().manifest.namespace.to_string();let head_revision=head.revision().to_string();
        if owner==self.source.namespace()||head.authority()!=AuthorityState::Authorized||head.manifest().manifest.profile.is_none(){
            return Err("E_AUTHORITY: independently owned trusted derivative required for a contextual clip".into());
        }
        let mut grants=self.context_grants(Some(&owner),None,b)?;
        if grants.is_empty(){return Err("E_PERMISSION: no independently signed contextual lease for this file and receiver revision".into());}
        let selected=if let Some(revision)=q["sourceRevision"].as_str(){
            Digest::from_str(revision)?;revision.to_owned()
        }else if grants.contains_key(&(owner.clone(),head_revision.clone())){head_revision.clone()}
        else if grants.len()==1{grants.keys().next().ok_or("E_PERMISSION: exact contextual source grant")?.1.clone()}
        else{return Err("E_AMBIGUOUS: more than one historical contextual revision is authorized; select its exact revision".into());};
        let grant=grants.remove(&(owner.clone(),selected.clone())).ok_or("E_PERMISSION: selected source revision has no contextual grant")?;
        let grant_memory=crate::native_program::value_bytes(&grant,b.limits.memory_bytes,0)?;
        let _grant=self.reserve_external(grant_memory.checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: context source grant")?)?;
        let reader=if selected==head_revision{head}else{
            drop(head);memory::open_reader(&path,Some(&selected),false,&self.trust,self.resident_bytes()?,b)?
        };
        if reader.manifest().manifest.namespace.to_string()!=owner||reader.revision().to_string()!=selected||
            reader.authority()!=AuthorityState::Authorized||grant["manifestChunk"]!=reader.manifest().chunk_digest()?.to_string(){
            return Err("E_STALE: selected contextual file does not contain its exact authorized native manifest".into());
        }
        let key=(owner.clone(),selected.clone());
        if let Ok(existing)=self.source_at(&owner,&selected){
            if existing.manifest().chunk_digest()?!=reader.manifest().chunk_digest()?{
                return Err("E_INTEGRITY: existing exact source manifest differs from selected native file".into());
            }
            drop(reader);
            let attached=self.attach_clip(&grant,cancel)?;
            return Ok(attached);
        }
        // The current registry retains a single restartable host path per
        // source namespace. Never silently replace a historical pinned file.
        if self.dependencies.contains_key(&owner)||self.dependency_paths.contains_key(&owner)||self.pinned_sources.keys().any(|(namespace,_)|namespace==&owner){
            return Err("E_CONFLICT: another source revision is already pinned in this workspace; preserve its retained tasks".into());
        }
        let required=reader.resident_bytes()?.checked_add(grant_memory.checked_mul(8).ok_or("E_LIMIT: context grant state")?)
            .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: contextual source retention")?;
        if required>b.limits.memory_bytes||required>self.available_memory()?{
            return Err("E_RESOURCE_EXHAUSTED: retained context source registry".into());
        }
        let reader=Arc::new(reader);self.dependencies.insert(owner.clone(),reader.clone());
        self.pinned_sources.insert(key.clone(),reader);self.dependency_paths.insert(owner.clone(),path);
        let attached=self.attach_clip(&grant,cancel);
        match attached{
            Ok(mut value)=>{
                self.incoming.push(directory);value["retainedSourceBytes"]=json!(bytes);value["receiverUnchanged"]=json!(true);
                value["canonicalMutation"]=json!(false);b.output(&value)?;Ok(value)
            },
            Err(error)=>{
                self.pinned_sources.remove(&key);self.dependencies.remove(&owner);self.dependency_paths.remove(&owner);Err(error)
            }
        }
    }

    pub(super) fn import_resource(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:&AtomicBool)->Result<Value>{
        self.import_resource_capture(q,budget,cancel,None)
    }
    pub(super) fn import_resource_capture(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:&AtomicBool,capture:Option<&Capture>)->Result<Value>{
        self.import_scoped_original(q,budget,cancel,capture,None)
    }
    pub(super) fn import_scoped_original(&mut self,q:&Value,budget:&mut Budget<'_>,cancel:&AtomicBool,capture:Option<&Capture>,reader:Option<&Value>)->Result<Value>{
        let path=Path::new(operative::field(q,"path")?);let mime=operative::field(q,"mime")?;
        if let Some(reader)=reader{
            // The recipient is chosen only by the authenticated E09 capture
            // call from the opening configuration. A public input request
            // cannot supply another reader or create an invocation grant.
            let (field,profile)=if research_text_mime(mime){("linguisticProvider",7)}
                else if mime.starts_with("image/"){("portraitProvider",8)}
                else{return Err("E_TYPE: no research reader for this original modality".into());};
            let configuration=self.task_runtime.as_ref().and_then(|v|v.get("research")).ok_or("E_PERMISSION: named research reader")?;
            if capture.is_none()||q["sourceReceipt"].is_null()||self.source.reader.manifest().manifest.profile!=Some(Profile::Executable(9))||
                !self.compute||!self.edit||self.output_only||configuration["executionAuthorized"]!=true||
                configuration["researchGrant"]!=true||configuration[field]!=*reader{
                return Err("E_PERMISSION: original read must name the exact opening research provider".into());
            }
            let selected=self.source_at(operative::field(reader,"namespace")?,operative::field(reader,"revision")?)?;
            if selected.authority()!=AuthorityState::Authorized||selected.manifest().manifest.profile!=Some(Profile::Executable(profile))||
                !selected.manifest().manifest.exports.contains_key(operative::field(reader,"operation")?){
                return Err("E_AUTHORITY: exact original research reader export required".into());
            }
        }
        if !admitted_input_mime(mime){return Err("E_TYPE: conventional input media type".into());}
        budget.charge(1,0)?;
        #[cfg(target_os="android")]
        let mut input=android_original_pipe::open(path)?;
        #[cfg(not(target_os="android"))]
        let mut input=std::fs::File::open(path)?;
        let before=input.metadata()?;
        #[cfg(target_os="android")]
        let sequential={
            use std::os::unix::fs::FileTypeExt;
            before.file_type().is_fifo()&&path.to_str().and_then(|value|value.strip_prefix("/proc/self/fd/"))
                .is_some_and(|fd|fd.parse::<i32>().is_ok_and(|value|value>=3)&&fd.bytes().all(|byte|byte.is_ascii_digit()))
                &&q.get("sourceReceipt").is_some()
        };
        #[cfg(not(target_os="android"))]
        let sequential=false;
        let expected=if sequential{
            q["expectedBytes"].as_u64().filter(|bytes|*bytes>0).ok_or("E_EVIDENCE: exact byte extent required for a live Nexus stream")?
        }else{before.len()};
        if q.get("expectedBytes").is_some_and(|bytes|bytes.as_u64()!=Some(expected)){
            return Err("E_INTEGRITY: selected original descriptor extent differs from its grant".into());
        }
        if q["sourceReceipt"]["contract"]=="asterion.web-original/1"&&capture.is_none(){return Err("E_PERMISSION: web source capture needs its authenticated native research reservation".into());}
        let original=original_receipt(q,expected,mime)?;
        let maximum=q["maximumBytes"].as_u64().unwrap_or(8u64<<30);
        if ((!before.is_file())&&!(sequential&&original.is_some()))||expected>maximum{
            return Err("E_RESOURCE_EXHAUSTED: selected original type/extent grant".into());
        }
        let available=budget.limits.memory_bytes.min(self.available_memory()?);
        if let Some(capture)=capture{if capture.path.exists(){
            let metadata=std::fs::symlink_metadata(&capture.path)?;if !metadata.file_type().is_file()||metadata.len()>capture.maximum_file_bytes{return Err("E_INTEGRITY: bounded retained original cache file".into());}
            let signing=self.signing.as_ref().ok_or("E_AUTHORITY: retained original acquisition owner")?.clone();let mut trust=self.trust.as_ref().clone();trust.keys.entry(capture.namespace).or_default().insert(signing.verifying_key().to_bytes());
            let source=Arc::new(memory::open_reader(&capture.path,capture.expected_revision.as_deref(),false,&trust,0,budget)?);
            if source.manifest().manifest.namespace!=capture.namespace||source.manifest().manifest.profile.is_some(){return Err("E_INTEGRITY: retained original native identity changed".into());}
            let snapshot=PackageSnapshot::new(source.clone());let observed=snapshot.record("objects",&capture.object.to_string(),budget)?.ok_or("E_INCOMPLETE: retained original resource")?;
            let receipt=original.as_ref().ok_or("E_EVIDENCE: current Nexus receipt required for retained source use")?;
            if observed["type"]!="native:resource"||observed["payload"]["sha256"]!=q["expectedSha256"]||observed["payload"]["size"]!=expected||observed["payload"]["mime"]!=mime||observed["payload"]["provenance"]["receipt"]!=immutable_original_receipt(receipt)?{return Err("E_INTEGRITY: retained native input no longer names the exact actual Nexus original".into());}
            let observed_metadata=snapshot.record("objects",&capture.metadata.to_string(),budget)?.ok_or("E_INCOMPLETE: retained original metadata")?;
            if observed_metadata!=metadata_record(capture.metadata,receipt)?{return Err("E_STALE: retained paired source metadata changed".into());}
            let metadata_digest=json!(operative::digest("native-acquisition-native-record",&observed_metadata)?);original_live(original.as_ref())?;
            return self.register_original(q,budget,capture.namespace,capture.object,source,trust,&signing,original.as_ref(),Some(capture),mime,expected,operative::field(q,"expectedSha256")?,metadata_digest,&capture.path,false,reader);
        }}
        admit_original_payload_read(expected,budget)?;
        let block_bytes=if let Some(capture)=capture{if capture.chunk_bytes>available/64{return Err("E_RESOURCE_EXHAUSTED: exact acquisition source chunk layout requires its declared working memory".into());}capture.chunk_bytes}else{(1u64<<20).min(available/64)};
        if block_bytes<4096{return Err("E_RESOURCE_EXHAUSTED: selected original streaming buffer".into());}
        let chunks_count=expected.div_ceil(block_bytes);
        let request_memory=crate::native_program::value_bytes(q,available,0)?.checked_mul(3).ok_or("E_LIMIT: input request workspace")?;
        let trust_memory=registration::trust_bytes(&self.trust)?;
        // Keep only bounded chunk references and the one source block. Their
        // JSON/native encodings coexist during construction of the resource.
        let retained=chunks_count.checked_mul(4096).and_then(|bytes|bytes.checked_add(request_memory))
            .and_then(|bytes|bytes.checked_add(trust_memory)).and_then(|bytes|bytes.checked_add(block_bytes+65536))
            .filter(|bytes|*bytes<=available/2).ok_or("E_RESOURCE_EXHAUSTED: selected original reference/authority retention")?;
        let working=available-retained;
        let directory=if capture.is_none(){Some(tempfile::tempdir()?)}else{None};
        let private=if let Some(capture)=capture{let path=tempfile::Builder::new().prefix(NEXUS_SOURCE_PENDING_PREFIX).rand_bytes(NEXUS_SOURCE_PENDING_RANDOM).tempfile_in(capture.path.parent().ok_or("E_PATH: acquisition source parent")?)?.into_temp_path();std::fs::remove_file(&path)?;Some(path)}else{None};
        let file=if let Some(private)=&private{private.to_path_buf()}else{directory.as_ref().ok_or("E_INVARIANT: temporary input directory")?.path().join("input.asterion")};
        budget.charge(6_400_000,0)?;
        let namespace=if let Some(capture)=capture{capture.namespace}else{NamespaceId::mint()?};let id=if let Some(capture)=capture{capture.object}else{SemanticId::mint(namespace)?};
        let signing=if capture.is_some(){self.signing.as_ref().ok_or("E_AUTHORITY: durable source capture needs its acquisition owner key")?.clone()}
            else{let mut seed=[0u8;32];getrandom::fill(&mut seed).map_err(|error|format!("E_ENTROPY: {error}"))?;let key=ed25519_dalek::SigningKey::from_bytes(&seed);seed.fill(0);key};
        let mut trust=self.trust.as_ref().clone();trust.keys.entry(namespace).or_default().insert(signing.verifying_key().to_bytes());
        let mut writer=input_store::InputWriter::create(&file,budget,working)?;
        if let Some(capture)=capture{writer=writer.limit_physical_bytes(capture.maximum_file_bytes)?;}
        let genesis=crate::native_storage::genesis(namespace,"host-selected input evidence",&signing,writer.budget())?;
        let genesis=writer.put(ChunkKind::AUTHORITY,&genesis)?;
        let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
        let mut chunks=Vec::new();chunks.try_reserve_exact(usize::try_from(chunks_count)?)?;
        let mut hash=Sha256::new();let mut size=0u64;let mut block=vec![0u8;usize::try_from(block_bytes)?];
        while size<expected{
            original_live(original.as_ref())?;
            let count=usize::try_from((expected-size).min(block_bytes))?;
            writer.budget().charge((count as u64).div_ceil(16)+1,count as u64)?;
            if sequential{
                let mut filled=0;
                while filled<count{
                    let n=read_original(&mut input,&mut block[filled..count],original.as_ref(),true,writer.budget())?;
                    if n==0{return Err("E_INTEGRITY: verified Nexus original pipe was truncated".into());}
                    filled+=n;
                }
            }else{input.read_exact(&mut block[..count])?;}
            hash.update(&block[..count]);
            let digest=writer.put(ChunkKind::NATIVE,&block[..count])?;
            chunks.push(json!({"chunk":digest.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":count}));size+=count as u64;
        }
        writer.budget().charge(1,1)?;let mut extra=[0u8;1];
        // An Android pipe has no meaningful mtime or stat extent; the exact
        // live descriptor grant, independently verified source hash, expected
        // byte count and observed EOF are its identity witness. Ordinary
        // files retain the inode/time check as well.
        if read_original(&mut input,&mut extra,original.as_ref(),sequential,writer.budget())?!=0||
            (!sequential&&!same_source(&before,&input.metadata()?)?){
            return Err("E_CONFLICT: selected original changed while captured".into());
        }
        drop(block);drop(input);
        let sha256=format!("{:x}",hash.finalize());
        original_live(original.as_ref())?;
        if q.get("expectedSha256").is_some_and(|expected|expected!=&sha256){return Err("E_INTEGRITY: incoming evidence digest changed".into());}
        let mut provenance=if let Some(receipt)=&original{let observation=if capture.is_some(){immutable_original_receipt(receipt)?}else{receipt.clone()};json!({"kind":if receipt["contract"]=="asterion.web-original/1"{"https_web_original"}else{"nexus_original"},"sourceDigest":sha256,"receipt":observation,
            "authorityStatus":"transport-bound observation; canonical claims require the pinned canonical authority","claimsCanonicalTruth":false})}
            else{json!({"kind":"host_selected_input","sourceDigest":sha256,"claimsCanonicalTruth":false})};
        if let Some(supplied)=original.as_ref().and_then(|value|value.get("provenance")){
            if !supplied.is_object(){return Err("E_TYPE: original experience provenance object".into());}
            provenance["originalProvenance"]=supplied.clone();
            if let Some(work)=supplied.get("sourceWork"){provenance["sourceWork"]=work.clone();}
        }
        let mut record=json!({"id":id.to_string(),"kind":"Object","type":"native:resource","payload":{"mime":mime,"size":size,"sha256":sha256,"chunks":chunks,
            "filename":q["filename"],"epistemic":"observed","provenance":provenance}});
        if let Some(receipt)=&original{for key in ["groups","memoryRights"]{if let Some(value)=receipt.get(key){record["payload"][key]=value.clone();}}}
        let native=native_value(&record)?;let bytes=cbor::encode(&native,Default::default())?;
        let digest=writer.put(ChunkKind::OBJECT,&bytes)?;drop(bytes);drop(native);drop(record);
        let mut index=MerkleMap{root:None}.insert(&mut writer,&id.key(),digest)?;let mut metadata_digest=Value::Null;
        if let Some(capture)=capture{let receipt=original.as_ref().ok_or("E_EVIDENCE: durable acquisition capture needs exact Nexus provenance")?;
            if capture.object.namespace!=namespace||capture.metadata.namespace!=namespace||capture.object==capture.metadata{return Err("E_IDENTITY: acquisition source native object ownership".into());}
            let record=metadata_record(capture.metadata,receipt)?;metadata_digest=json!(operative::digest("native-acquisition-native-record",&record)?);
            let bytes=cbor::encode(&native_value(&record)?,Default::default())?;let digest=writer.put(ChunkKind::OBJECT,&bytes)?;index=index.insert(&mut writer,&capture.metadata.key(),digest)?;
        }
        manifest.semantic_roots.insert("objects".into(),index.root.ok_or("E_INTERNAL: input index")?);
        let signed=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,0),&signing,writer.budget())?;
        let revision=crate::native_storage::revision(&signed.manifest,writer.budget())?;
        let source=writer.finish(signed,&trust,cancel)?;
        let retained_path=if let Some(capture)=capture{
            if capture.expected_revision.as_ref().is_some_and(|expected|expected!=&revision.to_string()){return Err("E_INTEGRITY: renewed original did not reconstruct its exact native source pin".into());}
            if capture.path.exists(){let saved=memory::open_reader(&capture.path,Some(&revision.to_string()),false,&trust,0,budget)?;
                if saved.revision()!=revision{return Err("E_INTEGRITY: acquisition source cache identity changed".into());}
            }else{budget.check()?;std::fs::hard_link(&file,&capture.path)?;operative::durable::sync_directory(capture.path.parent().ok_or("E_PATH: acquisition source cache")?)?;}
            capture.path.clone()
        }else{file.clone()};
        let result=self.register_original(q,budget,namespace,id,source,trust,&signing,original.as_ref(),capture,mime,size,&sha256,metadata_digest,&retained_path,true,reader)?;
        if let Some(directory)=directory{self.incoming.push(directory);}Ok(result)
    }
    fn register_original(&mut self,q:&Value,budget:&mut Budget<'_>,namespace:NamespaceId,id:SemanticId,source:Arc<Reader>,trust:TrustedKeys,signing:&ed25519_dalek::SigningKey,
        original:Option<&Value>,capture:Option<&Capture>,mime:&str,size:u64,sha256:&str,metadata_digest:Value,retained_path:&Path,payload_read:bool,reader:Option<&Value>)->Result<Value>{
        let revision=source.revision();let available=budget.limits.memory_bytes.min(self.available_memory()?);let request_memory=crate::native_program::value_bytes(q,available,0)?.checked_mul(3).ok_or("E_LIMIT: input request workspace")?;
        budget.charge(6_400_000,0)?;
        let lease_suffix=if let Some(receipt)=original{operative::digest("nexus-source-live-grant",receipt)?}else{String::new()};
        let lease=operative::leases::Lease{id:format!("input:{}:{lease_suffix}",id.local.iter().map(|byte|format!("{byte:02x}")).collect::<String>()),namespace:namespace.to_string(),
            revision:revision.to_string(),caller:self.source.namespace().into(),purpose:q["purpose"].as_str().unwrap_or("host-selected production input").into(),
            operations:BTreeSet::from(["query".into()]),selectors:std::iter::once(id.to_string()).chain(capture.map(|v|v.metadata.to_string())).map(|object|operative::leases::Selector{object,path:String::new()}).collect(),effects:BTreeSet::new(),
            not_before:if original.is_some(){0}else{self.now},expires:original.map(|receipt|receipt["expiresAtEpochMs"].as_u64().unwrap_or(0)/1000).unwrap_or(u64::MAX),cost:capture.map(|v|v.maximum_work).unwrap_or(u64::MAX),retention:BTreeSet::from(["local".into(),"export".into()]),delegate:false,epoch:0,parent:None,issuer:namespace.to_string()};
        if lease.expires<=self.now{return Err("E_REVOKED: selected original grant expired before native lease publication".into());}
        let signed=|entry:&operative::leases::Lease|->Result<Value>{
            let fingerprint=operative::digest("lease-authority",&entry.body()?)?;
            let hex=|bytes:&[u8]|bytes.iter().map(|byte|format!("{byte:02x}")).collect::<String>();
            let proof=json!({"publicKey":hex(&signing.verifying_key().to_bytes()),"signature":hex(&signing.sign(fingerprint.as_bytes()).to_bytes())});
            Ok(json!({"lease":entry,"proof":proof}))
        };
        let policy_for=|active:&operative::leases::Lease,chain:Vec<Value>|json!({
            "title":q["filename"],"object":id.to_string(),"purpose":active.purpose,"activeLease":active.id,"leases":chain,"bindings":{}});
        let(lease,policy,reader_policy)=if let Some(reader)=reader{
            budget.charge(12_800_000,0)?;
            let(parent,owner,specialist)=research_reads(lease,reader,&id.to_string())?;
            let shared=signed(&parent)?;
            let owner_policy=policy_for(&owner,vec![shared.clone(),signed(&owner)?]);
            let specialist_policy=policy_for(&specialist,vec![shared,signed(&specialist)?]);
            let key=(specialist.caller.clone(),operative::field(reader,"revision")?.to_owned(),namespace.to_string(),revision.to_string());
            (owner,owner_policy,Some((key,specialist,specialist_policy)))
        }else{
            let policy=policy_for(&lease,vec![signed(&lease)?]);
            (lease,policy,None)
        };
        let retained_source=source.resident_bytes()?.checked_add(registration::trust_bytes(&trust)?)
            .and_then(|bytes|bytes.checked_add(65536+retained_path.as_os_str().len()as u64)).ok_or("E_LIMIT: incoming source registry")?;
        let additional=if let Some((_,_,extra))=&reader_policy{crate::native_program::value_bytes(extra,available,0)?}else{0};
        let policy_memory=crate::native_program::value_bytes(&policy,available,0)?.checked_add(additional)
            .and_then(|bytes|bytes.checked_mul(8)).ok_or("E_LIMIT: incoming policy workspace")?;
        if retained_source.checked_add(policy_memory).and_then(|bytes|bytes.checked_add(request_memory)).is_none_or(|bytes|bytes>available){
            return Err("E_RESOURCE_EXHAUSTED: actual selected input native retention".into());
        }
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: input lease book")?;
        let mut clips=self.clips.lock().map_err(|_|"E_INTERNAL: input clip table")?;
        let generation=book.generation();
        let mut result=json!({"namespace":namespace.to_string(),"revision":revision.to_string(),"object":id.to_string(),"resource":id.to_string(),"mime":mime,"size":size,"sha256":sha256,
            "native_type":"native:resource","lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,"selector":"",
            "filename":q["filename"],"manifestChunk":source.manifest().chunk_digest()?.to_string(),"state":"observed_input","receiverUnchanged":true,
            "retainedNativeBytes":source.commit().committed_end,"originalPayloadBytesRead":if payload_read{size}else{0},
            "nativeInputPackageBuilt":payload_read,"metadataObject":capture.map(|v|v.metadata.to_string()),"metadataDigest":metadata_digest,"sourceGrantExpires":lease.expires});
        if let Some((_,specialist,_))=&reader_policy{
            result["readerResource"]=json!({"namespace":namespace.to_string(),"revision":revision.to_string(),
                "object":id.to_string(),"lease":specialist.id,"lease_epoch":specialist.epoch,"generation":generation,"selector":""});
        }
        budget.output(&result)?;budget.check()?;
        if let Some((key,_,extra))=reader_policy{clips.insert(key,extra);}
        clips.insert((self.source.namespace().into(),self.source.revision().into(),namespace.to_string(),revision.to_string()),policy);drop(clips);drop(book);
        self.trust=Arc::new(trust);self.dependencies.insert(namespace.to_string(),source.clone());
        self.pinned_sources.insert((namespace.to_string(),revision.to_string()),source);self.dependency_paths.insert(namespace.to_string(),retained_path.to_owned());
        result["budget"]=budget.receipt();Ok(result)
    }

    /// Explicit end of a temporary preparation lifetime. Authoritative files
    /// and retained task copies are never eligible. A host invokes this only
    /// after a prepared observation or task has captured its required closure.
    pub(super) fn release_input(&mut self,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let namespace=operative::field(q,"namespace")?;let revision=operative::field(q,"revision")?;
        NamespaceId::from_str(namespace)?;Digest::from_str(revision)?;b.charge(1,0)?;
        if namespace==self.source.namespace()||self.registered_views.contains_key(namespace){return Err("E_PERMISSION: only temporary original input may be released".into());}
        let Some(path)=self.dependency_paths.get(namespace).cloned()else{
            return Ok(json!({"released":true,"namespace":namespace,"revision":revision,"alreadyAbsent":true}));
        };
        let position=self.incoming.iter().position(|directory|path.parent()==Some(directory.path()))
            .ok_or("E_PERMISSION: input is not an owned temporary preparation file")?;
        let reader=self.dependencies.get(namespace).ok_or("E_INTEGRITY: temporary input registry")?;
        if reader.revision().to_string()!=revision||reader.manifest().manifest.profile.is_some(){return Err("E_STALE: temporary input revision changed".into());}
        if Arc::strong_count(reader)>2{return Err("E_PENDING: temporary input still has a live native reader; retry after its operation ends".into());}
        self.clips.lock().map_err(|_|"E_INTERNAL: original input clip registry")?.retain(|(_,_,owner,pin),_|owner!=namespace||pin!=revision);
        self.leases.lock().map_err(|_|"E_INTERNAL: original input handle registry")?.invalidate_handles()?;
        // The anonymous codec spool is only reusable during live authorized
        // input custody, never beyond its explicit release.
        self.video_spool.lock().map_err(|_|"E_INTERNAL: original video spool")?.take();
        self.pinned_sources.remove(&(namespace.to_owned(),revision.to_owned()));self.dependencies.remove(namespace);self.dependency_paths.remove(namespace);
        let owner=NamespaceId::from_str(namespace)?;Arc::make_mut(&mut self.trust).keys.remove(&owner);
        self.incoming.remove(position).close()?;
        Ok(json!({"released":true,"namespace":namespace,"revision":revision,"canonicalWrite":false,"originalLibraryBytesDeleted":false}))
    }
}
