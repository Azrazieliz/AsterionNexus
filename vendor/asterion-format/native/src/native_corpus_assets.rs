//! Exact acquired tensors become temporary native inputs to the existing
//! E09 full-file compiler. Only actual emitted chunks reach the candidate;
//! work paths and owner signing capabilities never enter file-owned inputs.
use super::*;
use ed25519_dalek::Signer;
use sha2::{Digest as HashDigest,Sha256};
use crate::neutral::identity::{Genesis,RevisionManifest};

pub(super) fn authored_corpus_asset<'a>(objective:&Value,media:&'a serde_json::Map<String,Value>,evidence:&'a [Value],
                                            b:&mut Budget<'_>)->Result<(&'a Value,&'a Value)>{
    let selected=operative::field(&objective["goals"],"authoredDocumentSha256")?;
    Digest::from_str(selected)?;
    let mut matches=media.values()
        .filter(|row|row["origin"]=="observed-input"&&row["descriptor"]["sha256"]==selected&&
            matches!(row["descriptor"]["mime"].as_str(),Some("text/plain"|"text/markdown")));
    let asset=matches.next().ok_or("E_EVIDENCE: selected written document was not admitted as an original")?;
    if matches.next().is_some(){return Err("E_EVIDENCE: authored document has more than one selected source".into());}
    let mut authority=None;
    for row in evidence{
        b.branch()?;
        if row["provenance"]["nativeAcquisition"]["sources"].as_array().is_some_and(|roots|
            roots.iter().any(|root|root==selected))&&row["rightsReceipt"].as_str().is_some_and(|receipt|!receipt.is_empty()){
            if authority.is_some_and(|prior:&Value|prior["rightsReceipt"]!=row["rightsReceipt"]){
                return Err("E_EVIDENCE: authored document has ambiguous original-use rights".into());
            }
            authority=Some(row);
        }
    }
    let authority=authority.ok_or("E_PERMISSION: authored document has no retained original-use receipt")?;
    Ok((asset,authority))
}

/// A constructor may select an admitted original, but may not turn a local
/// hash match or license claim into new source authority.
fn verify_asset_transfer_binding(expected:Option<&Value>,asset:&Value,own:bool)->Result<()> {
    let observed=asset["origin"]=="observed-input"||expected.is_some_and(|v|v["origin"]=="observed-input");
    if own&&!observed{return Ok(());}
    let expected=expected.ok_or("E_PERMISSION: constructor requested an ungranted acquired/media input")?;
    for field in ["resource","descriptor","origin","model","profile","state","acquisition","lineage","evidence","trainable"]{
        if expected.get(field)!=asset.get(field){return Err("E_INTEGRITY: constructor changed the actual acquired input provenance or bytes".into());}
    }
    if observed{
        if asset["claimsCanonicalTruth"]!=false||expected["claimsCanonicalTruth"]!=false{
            return Err("E_AUTHORITY: original media transfer cannot assert canonical truth".into());
        }
        for field in ["canonicalAssetId","rightsReceipt","memoryRights","provenance","groups","clockEvidence"]{
            if expected.get(field)!=asset.get(field){
                return Err("E_INTEGRITY: constructor changed original media identity, rights or source provenance".into());
            }
        }
    }
    Ok(())
}

struct Store<'a,'b>{inner:input_store::InputWriter<'a,'b>,work:&'a Work,puts:u64}
impl ChunkRead for Store<'_,'_>{
    fn get(&self,hash:Digest)->Result<neutral::Chunk>{self.inner.get(hash)}
    fn get_bounded(&self,hash:Digest,memory:u64,cancel:&AtomicBool)->Result<neutral::Chunk>{self.inner.get_bounded(hash,memory,cancel)}
}
impl ChunkWrite for Store<'_,'_>{
    fn put(&mut self,kind:ChunkKind,bytes:&[u8])->Result<Digest>{
        self.work.admit_growth((bytes.len()as u64).checked_add(neutral::container::RECORD_BYTES).ok_or("E_LIMIT: private input write extent")?,self.inner.budget())?;
        self.puts=self.puts.checked_add(1).ok_or("E_LIMIT: actual input write count")?;self.inner.put(kind,bytes)
    }
}
impl Store<'_,'_>{
    fn finish(mut self,manifest:SignedManifest,trust:&TrustedKeys,cancel:&AtomicBool)->Result<Arc<Reader>>{
        let encoded={let memory=self.inner.budget().limits.memory_bytes;let cell=std::cell::RefCell::new(self.inner.budget());
            let charge=|work|cell.borrow_mut().charge(work,0);manifest.workspace_bytes(memory/16,&charge)?;manifest.bytes_metered(&charge)?};
        let growth=self.puts.checked_add(1).and_then(|n|n.checked_mul(192)).and_then(|n|n.checked_add(8192))
            .and_then(|n|n.checked_add(encoded.len()as u64)).ok_or("E_LIMIT: private input commit storage")?;drop(encoded);
        self.work.admit_growth(growth,self.inner.budget())?;self.inner.finish(manifest,trust,cancel)
    }
}
fn actual_span(path:&Path,reference:&Value,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let size=reference["bytes"].as_u64().filter(|n|*n>0&&*n<=b.limits.memory_bytes/16).ok_or("E_RESOURCE_EXHAUSTED: bounded actual parameter span")?;
    let metadata=std::fs::symlink_metadata(path)?;if !metadata.file_type().is_file()||metadata.len()!=size{return Err("E_INTEGRITY: acquired span file or extent changed".into());}
    let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;let mut file=std::fs::File::open(path)?;let mut block=[0u8;65536];let mut sha=Sha256::new();
    while (bytes.len()as u64)<size{
        b.check()?;let count=usize::try_from((size-bytes.len()as u64).min(block.len()as u64))?;b.charge(count as u64*3+1,count as u64)?;
        file.read_exact(&mut block[..count])?;sha.update(&block[..count]);bytes.extend_from_slice(&block[..count]);
    }
    b.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0||format!("{:x}",sha.finalize())!=operative::field(reference,"sha256")?||
        Digest::chunk(ChunkKind::NATIVE,&bytes).to_string()!=operative::field(reference,"nativeDigest")?{return Err("E_INTEGRITY: acquired span bytes differ from the actual optimizer checkpoint".into());}
    Ok(bytes)
}
fn hex(bytes:&[u8])->String{bytes.iter().map(|byte|format!("{byte:02x}")).collect()}

fn exact_graph(value:&Value,expected:&Value,b:&mut Budget<'_>)->Result<bool>{
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    b.charge(bytes.div_ceil(8)+1,0)?;
    if value["version"]==1&&value["origin"]=="asterion-developed"&&value["nodes"].is_array(){
        if ["version","origin","inputs","nodes","outputs"].iter().all(|field|value[*field]==expected[*field]){
            let actual=value["parameters"].as_object().ok_or("E_TYPE: actual emitted graph parameters")?;let wanted=expected["parameters"].as_object().ok_or("E_TYPE: expected acquired graph parameters")?;
            if actual.keys().collect::<BTreeSet<_>>()==wanted.keys().collect::<BTreeSet<_>>()&&wanted.iter().all(|(name,source)|
                ["dtype","shape","bytes","sha256","chunks"].iter().all(|field|actual[name][*field]==source[*field])){return Ok(true);}
        }
    }
    Ok(false)
}
fn callable_graph(program:&Value,kernel:&str,expected:&Value,b:&mut Budget<'_>)->Result<bool>{
    // These are the locations actually consumed by native_kernels and
    // owned_decode. An equal graph in comments, a catalog or an uncalled
    // native-program function does not constitute an executable acquisition.
    match kernel{
        "tensor.program"=>exact_graph(program,expected,b),
        "tensor.flow"=>exact_graph(&program["field"],expected,b),
        "sequence.encode" if program["encode_only"]!=true=>exact_graph(&program["encoder"],expected,b),
        "sequence.decode"=>Ok(exact_graph(&program["forward"],expected,b)?||exact_graph(&program["encoder"],expected,b)?),
        _=>Ok(false),
    }
}
fn relocate_artwork_auxiliary(value:&mut Value,identities:&Value,owner:&Value,b:&mut Budget<'_>)->Result<()>{
    b.charge(1,0)?;
    if let Some(row)=value.as_object(){
        if row.len()==1{
            if let Some(key)=row.get("nativeRef"){
                let id=key.as_str().and_then(|key|identities.get(key)).ok_or("E_INTEGRITY: exact Artwork controller semantic relocation")?;
                *value=id.clone();return Ok(());
            }
            if row.get("nativeOwner")==Some(&Value::Bool(true)){
                *value=owner.clone();return Ok(());
            }
        }
    }
    match value{
        Value::Array(values)=>for row in values{relocate_artwork_auxiliary(row,identities,owner,b)?;},
        Value::Object(values)=>for row in values.values_mut(){relocate_artwork_auxiliary(row,identities,owner,b)?;},
        _=>{}
    }
    Ok(())
}
fn reconcile_graphs(native:&Value,graphs:&Value,assets:&Value,b:&mut Budget<'_>)->Result<()> {
    let mechanisms=native["records"]["mechanisms"].as_object().ok_or("E_TYPE: actual constructed mechanisms")?;
    let operations=native["operations"].as_object().ok_or("E_TYPE: actual constructed operation bindings")?;
    for acquired in graphs.as_object().ok_or("E_TYPE: actual acquired graph catalog")?.values(){
        if acquired["publication"]["schema"]=="asterion.acquired-artwork-production-operation/1"{
            let publication=&acquired["publication"];let op=operative::field(publication,"operation")?;
            let id=operations[op].as_str().ok_or("E_INCOMPLETE: actual Artwork controller operation")?;
            let mechanism=mechanisms.get(id).ok_or("E_INCOMPLETE: actual Artwork controller mechanism")?;
            let program=operative::field(&mechanism["payload"],"program")?;
            let actual=&native["records"]["objects"][program]["payload"];
            let mut expected=publication["program"].clone();
            relocate_artwork_auxiliary(&mut expected,&native["identities"],&native["namespace"],b)?;
            let roots=native["exports"][op]["closureRoots"].as_array().ok_or("E_INCOMPLETE: Artwork controller closure roots")?;
            let has_root=|id:&Value|roots.iter().any(|root|root["table"]=="mechanisms"&&root["id"]==*id);
            if native["exports"][op]["object"]!=id||mechanism["payload"]["nativeKernel"]!=publication["kernel"]||
                mechanism["payload"]["mode"]!=publication["mode"]||mechanism["payload"]["contract"]!=publication["contract"]||actual!=&expected||
                !has_root(&json!(id))||publication["dependencies"].as_array().is_none_or(|rows|rows.iter().any(|key|
                    key.as_str().and_then(|v|native["identities"].get(v)).is_none_or(|id|!has_root(id)))){
                return Err("E_INTEGRITY: actual Artwork ordinary image/edit operation or its signed dependencies changed".into());
            }
            continue;
        }
        let mut expected=acquired["program"].clone();
        for value in expected["parameters"].as_object_mut().ok_or("E_TYPE: actual acquired graph parameters")?.values_mut(){
            let asset=operative::field(value,"ownedAsset")?;*value=assets.get(asset).ok_or("E_INCOMPLETE: actual graph parameter asset")?["descriptor"].clone();
        }
        if let Some(publication)=acquired.get("publication"){
            if publication["schema"]!="asterion.acquired-artwork-production-head/1"{
                return Err("E_INTEGRITY: actual acquired Artwork publication declaration".into());
            }
            let operation=operative::field(publication,"operation")?;
            let id=operations[operation].as_str().ok_or("E_INCOMPLETE: actual acquired Artwork production operation")?;
            if native["exports"][operation]["object"]!=id{
                return Err("E_INCOMPLETE: actual acquired Artwork head is not exported by the full file".into());
            }
            let mechanism=mechanisms.get(id).ok_or("E_INCOMPLETE: actual acquired Artwork production mechanism")?;
            let kernel=operative::field(&mechanism["payload"],"nativeKernel")?;
            let program=operative::field(&mechanism["payload"],"program")?;
            let actual=&native["records"]["objects"][program]["payload"];
            let mut expected_program=publication["program"].clone();
            let graph=match kernel{"tensor.program"=>&mut expected_program,"tensor.flow"=>&mut expected_program["field"],
                "sequence.encode"=>&mut expected_program["encoder"],"sequence.decode"=>&mut expected_program["forward"],
                _=>return Err("E_INTEGRITY: actual Artwork production kernel changed".into())};
            for value in graph["parameters"].as_object_mut().ok_or("E_MODEL: exact Artwork publication parameters")?.values_mut(){
                let name=operative::field(value,"ownedAsset")?;
                *value=assets.get(name).ok_or("E_INCOMPLETE: actual Artwork production asset")?["descriptor"].clone();
            }
            if kernel!=publication["kernel"].as_str().ok_or("E_MODEL: actual Artwork publication kernel")?||
                mechanism["payload"]["contract"]!=publication["contract"]||actual!=&expected_program||
                !callable_graph(actual,kernel,&expected,b)?{
                return Err("E_INTEGRITY: full-file Artwork compiler altered the actual recovered production head".into());
            }
            continue;
        }
        let mut found=false;
        for(id,mechanism)in mechanisms{
            if !operations.values().any(|value|value==id){continue;}
            let kernel=mechanism["payload"]["nativeKernel"].as_str().or_else(||{
                native["construction"]["proposal"]["mechanisms"].as_array()?.iter().find_map(|row|
                    (native["identities"].get(row["key"].as_str()?)?==id).then(||row["kernel"].as_str()).flatten())
            }).ok_or("E_INCOMPLETE: actual callable kernel binding is absent from the constructed source")?;
            let program=operative::field(&mechanism["payload"],"program")?;
            let actual=native["records"]["objects"].get(program).ok_or("E_INCOMPLETE: callable acquired graph has no owned program")?;
            if callable_graph(&actual["payload"],kernel,&expected,b)?{found=true;break;}
        }
        if !found{return Err("E_INCOMPLETE: full-file construction did not connect an actual acquired topology to an owned callable mechanism".into());}
    }Ok(())
}

#[cfg(test)]mod future_callable_acquisition{
    use super::*;
    #[test]fn an_unused_matching_graph_cannot_count_as_a_callable_acquired_mechanism(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:1_000_000,read_bytes:0,output_bytes:1<<20,memory_bytes:8<<20,branches:1000,depth:32},&cancel);
        let graph=json!({"version":1,"origin":"asterion-developed","inputs":{"x":{"shape":[1]}},
            "parameters":{"w":{"dtype":"f32le","shape":[1],"bytes":4,"sha256":"actual-fixture-sha","chunks":[]}},
            "nodes":[{"id":"y","op":"mul","inputs":["x","w"],"attrs":{},"shape":[1]}],"outputs":{"value":"y"}});
        assert!(callable_graph(&graph,"tensor.program",&graph,&mut b).unwrap());
        assert!(!callable_graph(&json!({"unused":graph}),"native.program",&graph,&mut b).unwrap());
        assert!(!callable_graph(&json!({"unused":graph}),"tensor.flow",&graph,&mut b).unwrap());
        assert!(callable_graph(&json!({"field":graph}),"tensor.flow",&graph,&mut b).unwrap());
        let mut changed=graph.clone();changed["nodes"][0]["op"]=json!("add");
        assert!(!callable_graph(&changed,"tensor.program",&graph,&mut b).unwrap());
    }
}

impl NativeSession{
    /// Reuse the same signed native input and resource-transfer machinery as
    /// acquisition, without re-observing a rendered candidate or granting
    /// the constructor access to the task journal or work directory.
    pub(in crate::native_session) fn retained_methodology_media(&mut self,work:&Work,evidence:&Value,buffers:&RestoredBuffers,grant:&Value,
        request_digest:&str,maximum_bytes:u64,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let root=operative::field(evidence,"root")?;Digest::from_str(root)?;
        if evidence["native"]["schema"]!="asterion.retained-methodology-candidate/1"||
            operative::digest("native-retained-methodology-candidate",&evidence["native"])?!=root||
            grant["digest"]!=root||grant["expires"].as_u64().is_none_or(|n|n<=self.now)||
            grant["notBefore"].as_u64().is_none_or(|n|n>self.now){
            return Err("E_PERMISSION: private retained design input requires current exact source authority".into());
        }
        let realization=&evidence["native"]["realization"];
        let origin=operative::field(realization,"namespace")?;let revision=operative::field(realization,"revision")?;
        let mut sources=BTreeMap::new();let mut total=0u64;
        for artifact in realization["result"]["artifacts"].as_array().into_iter().flatten(){
            b.branch()?;let id=operative::field(artifact,"id")?;
            let buffer=buffers.get(&(origin.to_owned(),revision.to_owned(),id.to_owned())).ok_or("E_INTEGRITY: exact original artifact bytes missing")?;
            Digest::from_str(operative::field(artifact,"sha256")?)?;operative::field(artifact,"mime")?;
            total=total.checked_add(buffer.len()).filter(|n|*n<=maximum_bytes).ok_or("E_RESOURCE_EXHAUSTED: complete selected source representation extent")?;
            if buffer.descriptor()!=artifact["bytes"]||sources.insert(id,(artifact,buffer)).is_some(){return Err("E_INTEGRITY: duplicate or substituted selected original resource".into());}
        }
        if sources.len()!=buffers.len(){return Err("E_SCOPE: unrelated population artifacts cannot enter the selected construction".into());}
        if sources.is_empty(){return Ok(json!({}));}
        // A deterministic private transport identity supports restart after the
        // immutable link but before the work checkpoint is saved. It is not a
        // K01 identity, and never enters the canonical catalog.
        let pin=operative::digest("native-retained-methodology-input",&json!({"creator":self.source.namespace(),"revision":self.source.revision(),"request":request_digest,"source":root}))?;
        let hash=Sha256::digest(pin.as_bytes());let mut private_id=[0u8;16];private_id.copy_from_slice(&hash[..16]);
        private_id[6]=(private_id[6]&0x0f)|0x40;private_id[8]=(private_id[8]&0x3f)|0x80;
        let namespace=NamespaceId(private_id);namespace.validate()?;let owner=namespace.to_string();
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: private retained design source signing capability")?.clone();
        let mut trust=self.trust.as_ref().clone();trust.keys.entry(namespace).or_default().insert(key.verifying_key().to_bytes());
        let path=work.root.join(format!("retained-methodology-{pin}.asterion"));
        let maximum=b.limits.memory_bytes.min(self.available_memory()?)/2;
        let _working=self.reserve_external(maximum)?;
        let reader=if path.exists(){
            if !std::fs::symlink_metadata(&path)?.file_type().is_file(){return Err("E_PERMISSION: private retained design input must be an ordinary native file".into());}
            let saved=b.limits.memory_bytes;b.limits.memory_bytes=maximum;let opened=memory::open_reader(&path,None,false,&trust,0,b);b.limits.memory_bytes=saved;Arc::new(opened?)
        }else{
            let temporary=tempfile::Builder::new().prefix("retained-methodology-").tempfile_in(&work.root)?.into_temp_path();
            std::fs::remove_file(&temporary)?;work.admit_growth(neutral::container::HEADER_BYTES,b)?;
            let inner=input_store::InputWriter::create(&temporary,b,maximum)?;let mut store=Store{inner,work,puts:0};
            let genesis=crate::native_storage::genesis(namespace,"private retained original methodology input",&key,store.inner.budget())?;
            let genesis=store.put(ChunkKind::AUTHORITY,&genesis)?;let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
            let mut index=MerkleMap{root:None};let mut resources=serde_json::Map::new();
            for(id,(artifact,buffer))in &sources{
                let mut offset=0u64;let mut complete=Sha256::new();let mut chunks=Vec::new();
                let span=(maximum/64).min(1<<20).max(1);
                while offset<buffer.len(){
                    store.inner.budget().check()?;let end=buffer.len().min(offset.checked_add(span).ok_or("E_LIMIT: retained original span")?);
                    let bytes=buffer.read(offset,end,store.inner.budget())?;
                    if bytes.len()as u64!=end-offset{return Err("E_INTEGRITY: incomplete retained original artifact read".into());}
                    store.inner.budget().charge((bytes.len()as u64).checked_mul(2).ok_or("E_LIMIT: original byte digest")?,0)?;
                    complete.update(&bytes);let digest=store.put(ChunkKind::NATIVE,&bytes)?;
                    chunks.push(json!({"chunk":digest.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":bytes.len()}));
                    offset=end;
                }
                if artifact["sha256"]!=format!("{:x}",complete.finalize()){return Err("E_INTEGRITY: exact original artifact byte digest differs from its authenticated production receipt".into());}
                let object=SemanticId::mint(namespace)?;
                let record=json!({"id":object.to_string(),"kind":"Object","type":"owned:retained-methodology-input","payload":{
                    "mime":artifact["mime"],"size":buffer.len(),"sha256":artifact["sha256"],"chunks":chunks,
                    "sourceRoot":root,"sourceArtifact":id,"sourceNamespace":origin,"sourceRevision":revision,"claimsCanonicalTruth":false}});
                let bytes=cbor::encode(&native_value(&record)?,Default::default())?;let digest=store.put(ChunkKind::OBJECT,&bytes)?;
                index=index.insert(&mut store,&object.key(),digest)?;resources.insert((*id).to_owned(),json!(object.to_string()));
            }
            manifest.semantic_roots.insert("objects".into(),index.root.ok_or("E_INCOMPLETE: actual original resource set")?);
            manifest.discovery=native_value(&json!({"retainedMethodologyInput":{"pin":pin,"sourceRoot":root,"creator":self.source.namespace(),"resources":resources}}))?;
            let manifest=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,0),&key,store.inner.budget())?;
            let reader=store.finish(manifest,&trust,cancel)?;
            b.check()?;std::fs::hard_link(&temporary,&path)?;operative::durable::sync_directory(&work.root)?;reader
        };
        let metadata=projection(&reader.manifest().manifest.discovery)?;
        let binding=&metadata["retainedMethodologyInput"];
        let resources=binding["resources"].as_object().ok_or("E_INTEGRITY: private selected resource bindings")?;
        if reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile.is_some()||binding["pin"]!=pin||
            binding["sourceRoot"]!=root||binding["creator"]!=self.source.namespace()||
            resources.keys().map(String::as_str).collect::<BTreeSet<_>>()!=sources.keys().copied().collect::<BTreeSet<_>>(){
            return Err("E_INTEGRITY: private retained original resource scope changed".into());
        }
        let snapshot=PackageSnapshot::new(reader.clone());let input_revision=reader.revision().to_string();
        let not_before=grant["notBefore"].as_u64().ok_or("E_TYPE: original source grant start")?;
        let expires=grant["expires"].as_u64().ok_or("E_TYPE: original source grant expiry")?;
        let lease_id=operative::digest("native-retained-methodology-input-lease",&json!({"pin":pin,"revision":input_revision,"start":not_before,"expires":expires}))?;
        let lease=operative::leases::Lease{id:format!("retained-methodology-{lease_id}"),namespace:owner.clone(),revision:input_revision.clone(),caller:self.source.namespace().into(),
            purpose:"actual selected original design representation for independent K01 construction".into(),operations:BTreeSet::from(["query".into()]),
            selectors:resources.values().map(|id|Ok(operative::leases::Selector{object:id.as_str().ok_or("E_TYPE: retained source resource identity")?.into(),path:String::new()})).collect::<Result<_>>()?,
            effects:BTreeSet::new(),not_before,expires,cost:u64::MAX,retention:BTreeSet::from(["local".into(),"export".into()]),delegate:false,epoch:0,parent:None,issuer:owner.clone()};
        let mut media=serde_json::Map::new();let generation=self.leases.lock().map_err(|_|"E_INTERNAL: retained original lease book")?.generation();
        for(id,object)in resources{
            b.branch()?;let (artifact,buffer)=sources[id.as_str()];let object=object.as_str().ok_or("E_TYPE: original resource object")?;
            let row=snapshot.record("objects",object,b)?.ok_or("E_INCOMPLETE: actual original resource absent")?;
            let payload=&row["payload"];
            if row["type"]!="owned:retained-methodology-input"||payload["mime"]!=artifact["mime"]||payload["sha256"]!=artifact["sha256"]||
                payload["size"]!=buffer.len()||payload["sourceRoot"]!=root||payload["sourceArtifact"]!=*id||
                payload["sourceNamespace"]!=origin||payload["sourceRevision"]!=revision||payload["claimsCanonicalTruth"]!=false||
                payload["chunks"].as_array().is_none_or(Vec::is_empty){
                return Err("E_INTEGRITY: retained original resource descriptor or lineage changed".into());
            }
            let handle=json!({"namespace":owner,"revision":input_revision,"object":object,"lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,"selector":""});
            let descriptor=json!({"mime":payload["mime"],"size":payload["size"],"bytes":payload["size"],"sha256":payload["sha256"],"chunks":payload["chunks"]});
            media.insert(format!("retained-methodology:{root}/{id}"),json!({"origin":"observed-input","state":"materialized-evidence","resource":handle,"descriptor":descriptor,
                "evidence":[root],"lineage":{"rights":grant["rightsReceipt"],"provenance":evidence["native"]["provenance"],"sourceHash":artifact["sha256"],"sourceArtifact":id},
                "claimsCanonicalTruth":false}));
        }
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())});
        let policy=json!({"title":"Actual retained original design input","purpose":lease.purpose,"activeLease":lease.id,"leases":[{"lease":lease,"proof":proof}],"bindings":{}});
        let policy_memory=crate::native_program::value_bytes(&policy,b.limits.memory_bytes,0)?;
        let reader_memory=reader.resident_bytes()?;let retained=crate::native_program::value_bytes(&Value::Object(media.clone()),b.limits.memory_bytes,0)?
            .checked_mul(3).and_then(|n|n.checked_add(policy_memory.checked_mul(3)?)).and_then(|n|n.checked_add(reader_memory))
            .and_then(|n|n.checked_add((trust.keys.values().map(BTreeSet::len).sum::<usize>()as u64).checked_mul(512)?))
            .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained original input registration")?;
        drop(_working);
        if retained>b.limits.memory_bytes||retained>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: retained original resource and authority registration".into());}
        let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: retained original lease book")?;
        b.charge(6_400_000,0)?;book.admit(lease.clone(),&proof,|body,proof|verify_statement(&trust,&owner,"lease-authority",body,proof))?;
        book.authorize(&lease.id,self.source.namespace(),"query",self.now)?;drop(book);
        self.clips.lock().map_err(|_|"E_INTERNAL: retained original input clips")?.insert((self.source.namespace().into(),self.source.revision().into(),owner.clone(),input_revision.clone()),policy);
        self.trust=Arc::new(trust);self.dependencies.insert(owner.clone(),reader.clone());self.pinned_sources.insert((owner.clone(),input_revision),reader);self.dependency_paths.insert(owner,path);
        Ok(Value::Object(media))
    }

    fn acquired_descriptors(&self,work:&Work,state:&Value,parameters:&Value,defer_semantic:bool,b:&mut Budget<'_>)->Result<BTreeMap<String,(Value,Value)>>{
        let checkpoint=&state["acquisitionCheckpoint"];
        let storage=acquisition_storage::Storage::open(&work.root,work.storage,Some(checkpoint),b)?;storage.admit_metadata(b.limits.memory_bytes/16)?;
        let mut descriptors=BTreeMap::new();let mut retained=0u64;
        for(name,source)in parameters.as_object().ok_or("E_TYPE: actual acquired topology parameters")?{
            b.branch()?;
            // The private checkpoint still owns every initialized/learned
            // semantic master and Adam record. An unsupported optional bank
            // must not leave through a trained-candidate asset descriptor.
            if defer_semantic&&crate::owned_artwork_corpus::stochastic_detail::semantic_slot(name){continue}
            let result=if source["trainable"]==true{
                let saved=checkpoint["parameters"].get(name).ok_or("E_INCOMPLETE: actual completed native parameter absent")?;
                if saved["step"].as_u64().is_none_or(|n|n==0)||saved["acquisition"]["updates"].as_u64().is_none_or(|n|n==0)||saved["acquisition"]["evidence"].as_array().is_none_or(Vec::is_empty)||saved["acquisition"]["objectives"].as_array().is_none_or(Vec::is_empty){
                    return Err("E_EVIDENCE: initialized topology is not actually acquired intelligence".into());
                }
                let(descriptor,_)=storage.descriptor(&saved["tensor"],&source["shape"],"f32le",4,b)?;(descriptor,saved["acquisition"].clone())
            }else{
                if !source["chunks"].is_array()||source["acquisition"]["updates"].as_u64().is_none_or(|n|n==0){return Err("E_EVIDENCE: frozen parent lacks its actual acquired bytes".into());}
                let mut descriptor=source.clone();for key in ["trainable","acquisition","originModel","owned_name","initializer"]{descriptor.as_object_mut().ok_or("E_TYPE: acquired parent")?.remove(key);}
                (descriptor,source["acquisition"].clone())
            };
            retained=retained.checked_add(crate::native_program::value_bytes(&result.0,b.limits.memory_bytes,0)?).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: acquired native descriptor set")?;
            if retained>b.limits.memory_bytes/16{return Err("E_RESOURCE_EXHAUSTED: actual acquired descriptor set".into());}descriptors.insert(name.clone(),result);
        }Ok(descriptors)
    }
    fn acquired_input(&mut self,work:&Work,state:&Value,parameters:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,Value)>{
        let architecture=&super::corpus_acquisition::effective_proposal(state)["architecture"];
        use crate::owned_artwork_corpus::stochastic_detail as detail;
        let defer_semantic=detail::semantic(&architecture["source"]["imageProfile"])&&
            detail::eligible(&state["consumedCorpus"]["semanticDetailTeacher"],&state["incrementalLineage"]["retainedSemanticDetailTeacher"],&state["acquisitionCheckpoint"]).is_none();
        let base=if defer_semantic{Some(detail::publication_base(architecture,b)?)}else{None};
        let architecture=base.as_ref().unwrap_or(architecture);
        let descriptors=self.acquired_descriptors(work,state,parameters,defer_semantic,b)?;
        let namespace=NamespaceId::from_str(operative::field(state,"inputNamespace")?)?;let owner=namespace.to_string();
        let key=self.signing.as_ref().ok_or("E_AUTHORITY: private acquired-input signing capability")?.clone();
        let mut trust=self.trust.as_ref().clone();trust.keys.entry(namespace).or_default().insert(key.verifying_key().to_bytes());
        let model=operative::digest("native-owned-acquisition-artifact",&json!({"architecture":super::corpus_acquisition::effective_proposal(state)["architecture"],"checkpoint":state["acquisitionCheckpoint"]}))?;
        let path=work.root.join("acquired-inputs.asterion");let maximum=b.limits.memory_bytes.min(self.available_memory()?)/2;
        let _working=self.reserve_external(maximum)?;
        let reader=if path.exists(){
            let metadata=std::fs::symlink_metadata(&path)?;if !metadata.file_type().is_file(){return Err("E_PERMISSION: private acquired input must be an ordinary native file".into());}
            let saved=b.limits.memory_bytes;b.limits.memory_bytes=maximum;let result=memory::open_reader(&path,None,false,&trust,0,b);b.limits.memory_bytes=saved;Arc::new(result?)
        }else{
            // A unique temporary path is removed on failed construction. A
            // completed signed input is linked without replacing an earlier
            // immutable acquisition result; original spans remain untouched.
            let temporary=tempfile::Builder::new().prefix("acquired-input-").tempfile_in(&work.root)?;
            let temporary=temporary.into_temp_path();std::fs::remove_file(&temporary)?;
            work.admit_growth(neutral::container::HEADER_BYTES,b)?;
            let inner=input_store::InputWriter::create(&temporary,b,maximum)?;let mut store=Store{inner,work,puts:0};
            let genesis=crate::native_storage::genesis(namespace,"temporary actual owned acquisition input",&key,store.inner.budget())?;
            let genesis=store.put(ChunkKind::AUTHORITY,&genesis)?;let mut manifest=RevisionManifest::new(namespace,genesis,None)?;
            let mut index=MerkleMap{root:None};let mut resources=serde_json::Map::new();
            for(name,(descriptor,acquisition))in &descriptors{
                store.inner.budget().branch()?;let mut complete=Sha256::new();let mut extent=0u64;
                for reference in descriptor["chunks"].as_array().ok_or("E_TYPE: actual acquired parameter chunk coverage")?{
                    let hash=Digest::from_str(operative::field(reference,"chunk")?)?;
                    let bytes=if parameters[name]["trainable"]==true{
                        let references=state["acquisitionCheckpoint"]["parameters"][name]["tensor"]["nativeSpans"].as_array().ok_or("E_INTEGRITY: actual acquired span list")?;
                        let span=references.iter().find(|span|span["nativeDigest"]==hash.to_string()).ok_or("E_INTEGRITY: actual acquired parameter chunk lacks its source span")?;
                        actual_span(&acquisition_storage::span_path(&work.root,span)?,span,store.inner.budget())?
                    }else{
                        let actual=self.source.reader.reference(hash)?;
                        if actual.kind!=ChunkKind::NATIVE||actual.raw_bytes!=reference["bytes"].as_u64().ok_or("E_TYPE: actual parent chunk bytes")?{return Err("E_INTEGRITY: actual acquired parent chunk differs".into());}
                        store.inner.budget().charge(actual.raw_bytes.div_ceil(16)+1,actual.raw_bytes)?;
                        self.source.reader.get_bounded(hash,maximum/8,cancel)?.bytes
                    };
                    if reference["kind"]!=ChunkKind::NATIVE.0||reference["bytes"]!=bytes.len()as u64||store.put(ChunkKind::NATIVE,&bytes)?!=hash{return Err("E_INTEGRITY: acquired native input chunk changed".into());}
                    store.inner.budget().charge(bytes.len()as u64+1,0)?;complete.update(&bytes);extent=extent.checked_add(bytes.len()as u64).ok_or("E_LIMIT: complete acquired resource extent")?;
                }
                if descriptor["bytes"]!=extent||descriptor["sha256"]!=format!("{:x}",complete.finalize()){return Err("E_INTEGRITY: actual native input does not cover its complete acquired tensor".into());}
                let id=SemanticId::mint(namespace)?;
                let record=json!({"id":id.to_string(),"kind":"Object","type":"owned:acquired-parameter-input","payload":{"mime":"application/octet-stream",
                    "size":descriptor["bytes"],"sha256":descriptor["sha256"],"chunks":descriptor["chunks"],"dtype":"f32le","shape":descriptor["shape"],
                    "model":model,"parameter":name,"acquisition":acquisition,"canonicalWrite":false,"independentAcceptance":false}});
                let bytes=cbor::encode(&native_value(&record)?,Default::default())?;let hash=store.put(ChunkKind::OBJECT,&bytes)?;index=index.insert(&mut store,&id.key(),hash)?;
                resources.insert(name.clone(),json!(id.to_string()));
            }
            manifest.semantic_roots.insert("objects".into(),index.root.ok_or("E_INCOMPLETE: actual acquired native inputs")?);
            manifest.discovery=native_value(&json!({"acquisitionInput":{"model":model,"producer":self.source.namespace(),"revision":self.source.revision(),"resources":resources}}))?;
            let manifest=crate::native_storage::sign(manifest,AuthorityScope::publication(namespace,0),&key,store.inner.budget())?;
            let reader=store.finish(manifest,&trust,cancel)?;
            b.check()?;std::fs::hard_link(&temporary,&path)?;operative::durable::sync_directory(&work.root)?;reader
        };
        let metadata=projection(&reader.manifest().manifest.discovery)?;
        if reader.manifest().manifest.namespace!=namespace||reader.manifest().manifest.profile.is_some()||metadata["acquisitionInput"]["model"]!=model||
            metadata["acquisitionInput"]["producer"]!=self.source.namespace()||metadata["acquisitionInput"]["revision"]!=self.source.revision(){return Err("E_INTEGRITY: recovered acquired input belongs to another actual acquisition".into());}
        let resources=metadata["acquisitionInput"]["resources"].as_object().ok_or("E_TYPE: actual acquired input resource bindings")?;
        if resources.keys().collect::<BTreeSet<_>>()!=descriptors.keys().collect::<BTreeSet<_>>(){return Err("E_INTEGRITY: recovered acquired input parameter set differs".into());}
        let snapshot=PackageSnapshot::new(reader.clone());let revision=reader.revision().to_string();
        for(name,object)in resources{
            let row=snapshot.record("objects",object.as_str().ok_or("E_TYPE: acquired native object")?,b)?.ok_or("E_INCOMPLETE: actual acquired native resource")?;
            let descriptor=&descriptors[name].0;let payload=&row["payload"];
            if row["type"]!="owned:acquired-parameter-input"||payload["size"]!=descriptor["bytes"]||payload["sha256"]!=descriptor["sha256"]||payload["chunks"]!=descriptor["chunks"]||
                payload["shape"]!=descriptor["shape"]||payload["dtype"]!="f32le"||payload["acquisition"]!=descriptors[name].1||payload["model"]!=model||payload["parameter"]!=*name{
                return Err("E_INTEGRITY: recovered acquired bytes or actual update lineage differs".into());
            }
        }
        let lease=operative::leases::Lease{id:format!("acquisition-input-{model}"),namespace:owner.clone(),revision:revision.clone(),caller:self.source.namespace().into(),
            purpose:"actual acquired parameters for independent native file construction".into(),operations:BTreeSet::from(["query".into()]),
            selectors:resources.values().map(|id|Ok(operative::leases::Selector{object:id.as_str().ok_or("E_TYPE: acquired object")?.into(),path:String::new()})).collect::<Result<_>>()?,
            effects:BTreeSet::new(),not_before:self.now,expires:u64::MAX,cost:u64::MAX,retention:BTreeSet::from(["local".into(),"export".into()]),delegate:false,epoch:0,parent:None,issuer:owner.clone()};
        let fingerprint=operative::digest("lease-authority",&lease.body()?)?;
        let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(fingerprint.as_bytes()).to_bytes())});
        let policy=json!({"title":"Actual acquired parameter input","purpose":lease.purpose,"activeLease":lease.id,"leases":[{"lease":lease,"proof":proof}],"bindings":{}});
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: acquisition input lease book")?.generation();let mut assets=serde_json::Map::new();
        for(name,(descriptor,acquisition))in &descriptors{
            let handle=json!({"namespace":owner,"revision":revision,"object":resources[name],"lease":lease.id,"lease_epoch":lease.epoch,"generation":generation,"selector":""});
            assets.insert(format!("{model}/{name}"),json!({"origin":"asterion-developed","state":"trained_candidate","model":model,"profile":state["request"]["derivative"],
                "resource":handle,"descriptor":descriptor,"acquisition":acquisition,"lineage":[state["baseline"]],"evidence":acquisition["evidence"],
                "trainable":parameters[name]["trainable"]==true,
                "sourceProposal":operative::digest("native-owned-architecture",&super::corpus_acquisition::effective_proposal(state)["architecture"])?,
                "inputAuthority":"immutable-host-granted-acquisition-artifact","independentAcceptance":[]}));
        }
        let reader_memory=reader.resident_bytes()?;
        let policy_memory=crate::native_program::value_bytes(&policy,b.limits.memory_bytes,0)?;
        let trust_memory=(trust.keys.values().map(BTreeSet::len).sum::<usize>()as u64).checked_mul(512).ok_or("E_LIMIT: actual acquired input trust retention")?;
        let footprint=crate::native_program::value_bytes(&Value::Object(assets.clone()),b.limits.memory_bytes,0)?.checked_mul(3)
            .and_then(|n|n.checked_add(reader_memory)).and_then(|n|n.checked_add(policy_memory.checked_mul(3)?))
            .and_then(|n|n.checked_add(trust_memory)).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: complete acquired input registration")?;
        drop(_working);
        if footprint>b.limits.memory_bytes||footprint>self.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: actual acquired input retained host state".into());}
        let mut book=self.leases.lock().map_err(|_|"E_INTERNAL: acquisition input lease book")?;
        b.charge(6_400_000,0)?;book.admit(lease.clone(),&proof,|body,proof|verify_statement(&trust,&owner,"lease-authority",body,proof))?;
        book.authorize(&lease.id,self.source.namespace(),"query",self.now)?;drop(book);
        self.clips.lock().map_err(|_|"E_INTERNAL: acquired input clip table")?.insert((self.source.namespace().into(),self.source.revision().into(),owner.clone(),revision.clone()),policy);
        self.trust=Arc::new(trust);self.dependencies.insert(owner.clone(),reader.clone());self.pinned_sources.insert((owner.clone(),revision),reader);self.dependency_paths.insert(owner,path);
        let mut graphs=serde_json::Map::new();
        for(name,source)in architecture["programs"].as_object().ok_or("E_TYPE: actual acquired graph entries")?{
            let mut program=source.clone();for(parameter,value)in program["parameters"].as_object_mut().ok_or("E_TYPE: actual acquired graph parameters")?{*value=json!({"ownedAsset":format!("{model}/{parameter}")});}
            graphs.insert(format!("{model}/{name}"),json!({"program":program,"contract":architecture["boundaries"][name],"model":model,
                "architecture":operative::digest("native-owned-architecture",architecture)?,"entry":name,"state":"trained_candidate","source":architecture["source"]}));
        }
        // The acquired E01 corpus owns an actual shared codec and regional
        // field. Recover their exact production cuts from the same signed
        // architecture used for optimization, never ask a sequence decoder
        // to reconstruct another graph or invent the inference parameters.
        if crate::owned_artwork_corpus::enabled(architecture)?{
            let heads=crate::native_session::initial_acquisition::artwork_corpus_publication_heads(architecture,b)?;
            let mut composition_vocabulary=if crate::owned_artwork_corpus::composition::enabled(&architecture["source"]["imageProfile"]){
                crate::owned_artwork_corpus::composition::vocabulary(&state["consumedCorpus"]["ordinaryCompositionTeachers"],
                    &state["incrementalLineage"]["retainedOrdinaryCompositionTeachers"],&state["acquisitionCheckpoint"],b)?
            }else{None};
            if let Some(vocabulary)=composition_vocabulary.as_mut(){if !defer_semantic&&detail::semantic(&architecture["source"]["imageProfile"]){
                vocabulary["trainedDetailVocabulary"]=crate::owned_artwork_corpus::composition::detail_vocabulary(
                    &state["consumedCorpus"]["ordinaryCompositionDetailTeachers"],&state["incrementalLineage"]["retainedOrdinaryCompositionDetailTeachers"],
                    &state["acquisitionCheckpoint"],b)?;
            }}
            let position_context=if !defer_semantic&&detail::positioned(&architecture["source"]["imageProfile"]){
                detail::position_publication(&state["consumedCorpus"]["globalDetailPositionTeachers"],
                    &state["incrementalLineage"]["retainedGlobalDetailPositionTeachers"],&state["acquisitionCheckpoint"])
            }else{None};
            let workspace=crate::native_program::value_bytes(&heads,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual Artwork production projection")?;
            let _head_workspace=self.reserve_external(workspace)?;
            for(name,head)in heads.as_object().ok_or("E_MODEL: actual acquired Artwork production roster")?{
                b.branch()?;
                let mut graph=head["graph"].clone();
                let mut program=head["program"].clone();
                let kernel=operative::field(head,"kernel")?;
                let book=match kernel{
                    "tensor.program"=>&mut program,
                    "tensor.flow"=>&mut program["field"],
                    "sequence.encode"=>&mut program["encoder"],
                    "sequence.decode"=>&mut program["forward"],
                    _=>return Err("E_MODEL: actual Artwork production kernel".into()),
                };
                for target in [&mut graph,book]{
                    for(parameter,value)in target["parameters"].as_object_mut().ok_or("E_MODEL: actual acquired Artwork production parameter")?{
                        let key=format!("{model}/{parameter}");
                        if !assets.contains_key(&key){return Err("E_INTEGRITY: Artwork production head requires an unacquired parameter".into());}
                        *value=json!({"ownedAsset":key});
                    }
                }
                if name=="context"{if let Some(vocabulary)=&composition_vocabulary{
                    program["artworkCompositionControls"]=vocabulary.clone();
                }}
                if name=="detail-flow"{if let Some(position)=&position_context{
                    program["artworkIndependentDetailFlow"]["globalDetailPosition"]=position.clone();
                }}
                let entry=format!("artwork-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":graph,"contract":head["contract"],"model":model,
                    "architecture":operative::digest("native-owned-architecture",architecture)?,
                    "entry":entry,"state":"trained_candidate","source":{"namespace":architecture["source"]["namespace"],"revision":architecture["source"]["revision"],
                        "operation":architecture["source"]["operation"],"imageProfile":architecture["source"]["imageProfile"]},
                    "publication":{"schema":"asterion.acquired-artwork-production-head/1","operation":head["operation"],"kernel":kernel,
                        "program":program,"contract":head["contract"]}}));
            }
            let auxiliaries=crate::native_session::initial_acquisition::artwork_corpus_auxiliary_operations(architecture,b)?;
            for(name,publication)in auxiliaries.as_object().ok_or("E_MODEL: actual Artwork ordinary production operations")?{
                let entry=format!("artwork-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":publication["program"],"contract":publication["contract"],"model":model,
                    "architecture":operative::digest("native-owned-architecture",architecture)?,
                    "entry":entry,"state":"source-constructed","publication":publication}));
            }
        }
        if crate::owned_geometry_corpus_flow::enabled(architecture){
            let hierarchy=crate::owned_geometry_hierarchy_evidence::eligible(&state["consumedCorpus"]["geometryHierarchyTeachers"],
                &state["incrementalLineage"]["retainedGeometryHierarchyTeachers"],&state["acquisitionCheckpoint"]);
            let articulated=crate::owned_geometry_hierarchy_evidence::eligible_articulated(&state["consumedCorpus"]["articulatedHierarchyTeachers"],
                &state["incrementalLineage"]["retainedArticulatedHierarchyTeachers"],&state["acquisitionCheckpoint"]);
            let articulated_reference=crate::owned_geometry_hierarchy_evidence::eligible_articulated_reference(&state["consumedCorpus"]["articulatedHierarchyTeachers"],
                &state["incrementalLineage"]["retainedArticulatedHierarchyTeachers"],&state["acquisitionCheckpoint"]);
            let heads=crate::native_session::initial_acquisition::geometry_corpus_publication_heads(architecture,hierarchy,articulated||articulated_reference,b)?;
            let workspace=crate::native_program::value_bytes(&heads,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual geometry production projection")?;
            let _head_workspace=self.reserve_external(workspace)?;
            for(name,head)in heads.as_object().ok_or("E_MODEL: actual acquired geometry production roster")?{
                b.branch()?;let mut graph=head["graph"].clone();let mut program=head["program"].clone();
                let kernel=operative::field(head,"kernel")?;
                let book=match kernel{"tensor.program"=>&mut program,"tensor.flow"=>&mut program["field"],"sequence.encode"=>&mut program["encoder"],
                    "sequence.decode"=>&mut program["forward"],_=>return Err("E_MODEL: actual geometry production kernel".into())};
                for target in [&mut graph,book]{
                    for(parameter,value)in target["parameters"].as_object_mut().ok_or("E_MODEL: actual geometry production parameter")?{
                        let key=format!("{model}/{parameter}");
                        if !assets.contains_key(&key){return Err("E_INTEGRITY: geometry production head requires an unacquired parameter".into());}
                        *value=json!({"ownedAsset":key});
                    }
                }
                let entry=format!("geometry-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":graph,"contract":head["contract"],"model":model,
                    "architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,"state":"trained_candidate",
                    "publication":{"schema":"asterion.acquired-geometry-production-head/1","operation":head["operation"],"kernel":kernel,
                        "program":program,"contract":head["contract"]}}));
            }
            let auxiliaries=crate::native_session::initial_acquisition::geometry_corpus_auxiliary_operations(architecture,hierarchy,articulated,articulated_reference,b)?;
            for(name,publication)in auxiliaries.as_object().ok_or("E_MODEL: actual geometry ordinary production operations")?{
                let entry=format!("geometry-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":publication["program"],"contract":publication["contract"],
                    "model":model,"architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,
                    "state":"source-constructed","publication":publication}));
            }
        }
        if crate::owned_animation_corpus::enabled(architecture){
            let mut heads=crate::native_session::initial_acquisition::animation_corpus_publication_heads(architecture,b)?;
            if crate::owned_animation_corpus::appearance_memory::retained_teacher(&state["consumedCorpus"]["causalMotionTeacher"],
                &state["incrementalLineage"]["retainedCausalMotionTeacher"],&state["acquisitionCheckpoint"]).is_some(){
                // Publish an alias of the actual learned construction
                // graph, sharing the same admitted numerical assets. The
                // signed export is the capability marker: older models or
                // unconsumed teacher objectives never change serving.
                let mut head=heads.get("native-construction").ok_or("E_MODEL: actual acquired appearance relation projection")?.clone();
                let previous=operative::field(&head,"operation")?;
                let prefix=previous.strip_suffix("/native-construction").ok_or("E_MODEL: actual E04 acquired head family")?;
                let operation=format!("{prefix}/causal-motion-construction");
                head["operation"]=json!(operation);head["contract"]["id"]=json!(format!("asterion.e04.{operation}/1"));
                head["contract"]["applicability"]=json!(format!("owned-e04-{operation}"));
                heads.as_object_mut().ok_or("E_MODEL: actual animation head roster")?.insert("causal-motion-construction".into(),head);
            }
            let workspace=crate::native_program::value_bytes(&heads,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual animation production projection")?;
            let _head_workspace=self.reserve_external(workspace)?;
            for(name,head)in heads.as_object().ok_or("E_MODEL: actual acquired animation production roster")?{
                if matches!(name.as_str(),"spatial-rotation"|"spatial-translation"){
                    let (current,inherited,schema)=if name=="spatial-translation"{(&state["consumedCorpus"]["authoredMetricTravel"],
                        &state["incrementalLineage"]["retainedAuthoredMetricTravelTeacher"],crate::owned_spatial_translation::MARKER)}else{
                        (&state["consumedCorpus"]["authoredSpatialMotion"],&state["incrementalLineage"]["retainedAuthoredSpatialTeacher"],crate::owned_spatial_rotation::MARKER)};
                    let actual=&state["acquisitionCheckpoint"]["parameters"]["parameter/spatial_plan.logits.weight"]["acquisition"]["evidence"];
                    if ![current,inherited].into_iter().any(|teacher|teacher["schema"]==schema&&
                        actual.as_array().is_some_and(|roots|roots.contains(&teacher["sampleDigest"]))){continue;}
                }

                b.branch()?;let mut graph=head["graph"].clone();let mut program=head["program"].clone();
                let kernel=operative::field(head,"kernel")?;
                let book=match kernel{"tensor.program"=>&mut program,"tensor.flow"=>&mut program["field"],"sequence.encode"=>&mut program["encoder"],
                    "sequence.decode"=>&mut program["forward"],_=>return Err("E_MODEL: actual animation production kernel".into())};
                for target in [&mut graph,book]{
                    for(parameter,value)in target["parameters"].as_object_mut().ok_or("E_MODEL: actual animation production parameter")?{
                        let key=format!("{model}/{parameter}");
                        if !assets.contains_key(&key){return Err("E_INTEGRITY: animation production head requires an unacquired parameter".into());}
                        *value=json!({"ownedAsset":key});
                    }
                }
                let entry=format!("animation-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":graph,"contract":head["contract"],"model":model,
                    "architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,"state":"trained_candidate",
                    "publication":{"schema":"asterion.acquired-animation-production-head/1","operation":head["operation"],"kernel":kernel,
                        "program":program,"contract":head["contract"]}}));
            }
            let auxiliaries=crate::native_session::initial_acquisition::animation_corpus_auxiliary_operations(architecture,b)?;
            for(name,publication)in auxiliaries.as_object().ok_or("E_MODEL: actual animation ordinary production operations")?{
                let entry=format!("animation-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":publication["program"],"contract":publication["contract"],
                    "model":model,"architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,
                    "state":"source-constructed","publication":publication}));
            }
        }
        if crate::owned_sound_corpus::enabled(architecture){
            let heads=crate::native_session::initial_acquisition::sound_corpus_publication_heads(architecture,b)?;
            let workspace=crate::native_program::value_bytes(&heads,b.limits.memory_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual sound production projection")?;
            let _head_workspace=self.reserve_external(workspace)?;
            for(name,head)in heads.as_object().ok_or("E_MODEL: actual acquired sound production roster")?{
                b.branch()?;let mut graph=head["graph"].clone();let mut program=head["program"].clone();
                let kernel=operative::field(head,"kernel")?;
                let book=match kernel{"tensor.program"=>&mut program,"tensor.flow"=>&mut program["field"],"sequence.encode"=>&mut program["encoder"],
                    "sequence.decode"=>&mut program["forward"],_=>return Err("E_MODEL: actual sound production kernel".into())};
                for target in [&mut graph,book]{
                    for(parameter,value)in target["parameters"].as_object_mut().ok_or("E_MODEL: actual sound production parameter")?{
                        let key=format!("{model}/{parameter}");
                        if !assets.contains_key(&key){return Err("E_INTEGRITY: sound production head requires an unacquired parameter".into());}
                        *value=json!({"ownedAsset":key});
                    }
                }
                let entry=format!("sound-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":graph,"contract":head["contract"],"model":model,
                    "architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,"state":"trained_candidate",
                    "publication":{"schema":"asterion.acquired-sound-production-head/1","operation":head["operation"],"kernel":kernel,
                        "program":program,"contract":head["contract"]}}));
            }
            let auxiliaries=crate::native_session::initial_acquisition::sound_corpus_auxiliary_operations(architecture,b)?;
            for(name,publication)in auxiliaries.as_object().ok_or("E_MODEL: actual sound ordinary production operations")?{
                let entry=format!("sound-production/{name}");
                graphs.insert(format!("{model}/{entry}"),json!({"program":publication["program"],"contract":publication["contract"],
                    "model":model,"architecture":operative::digest("native-owned-architecture",architecture)?,"entry":entry,
                    "state":"source-constructed","publication":publication}));
            }
        }
        Ok((Value::Object(assets),Value::Object(graphs)))
    }

    /// Materialize bytes returned by an actually invoked pure specialist before
    /// its transient production context disappears. Reuse the acquisition
    /// candidate-span store; never depend on an invented persistent handle.
    pub(in crate::native_session) fn stage_specialist_artifact(&self,work:&Work,artifact:&Value,maximum:u64,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<(Value,Value)>{
        let mime=operative::field(artifact,"mime")?;
        let octets=artifact["bytes"].get("nativeBytes").unwrap_or(&artifact["bytes"]).as_array().ok_or("E_TYPE: actual specialist artifact bytes")?;
        let size=u64::try_from(octets.len())?;
        if size==0||size>maximum{return Err("E_RESOURCE_EXHAUSTED: granted specialist artifact extent".into());}
        let span_limit=(b.limits.memory_bytes/64).min(1<<20);
        if span_limit==0||size.div_ceil(span_limit)>65536{return Err("E_RESOURCE_EXHAUSTED: bounded specialist artifact spans".into());}
        let _buffer=self.reserve_external(span_limit.checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: specialist artifact workspace")?)?;
        let mut complete=Sha256::new();let mut refs=Vec::new();let mut spans=BTreeMap::new();
        for row in octets.chunks(usize::try_from(span_limit)?){
            b.check()?;if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: specialist artifact transfer".into());}
            let extent=u64::try_from(row.len())?;b.charge(extent.checked_mul(4).ok_or("E_LIMIT: specialist octet verification")?,0)?;
            let mut bytes=Vec::new();bytes.try_reserve_exact(row.len())?;
            for octet in row{bytes.push(u8::try_from(octet.as_u64().ok_or("E_TYPE: actual specialist octet")?)?);}
            complete.update(&bytes);let sha=format!("{:x}",Sha256::digest(&bytes));let pin=Digest::chunk(ChunkKind::NATIVE,&bytes).to_string();
            let reference=json!({"sha256":sha,"nativeDigest":pin,"bytes":extent});
            let path=work.root.join(format!("candidate-span-{pin}"));
            if path.exists(){if actual_span(&path,&reference,b)?!=bytes{return Err("E_INTEGRITY: retained specialist artifact span changed".into());}}
            else{work.admit_growth(extent.checked_mul(2).ok_or("E_LIMIT: specialist artifact storage")?,b)?;input_store::retain_output(b,extent)?;operative::durable::create_immutable(&path,&bytes)?;}
            refs.push(json!({"chunk":pin,"kind":ChunkKind::NATIVE.0,"bytes":extent}));
            spans.insert(pin,json!({"kind":ChunkKind::NATIVE.0,"acquisitionCandidateSpan":reference}));
        }
        let sha=format!("{:x}",complete.finalize());
        if artifact.get("sha256").is_some_and(|v|v!=&sha)||artifact.get("size").is_some_and(|v|v!=size){return Err("E_INTEGRITY: actual specialist artifact digest or extent differs".into());}
        Ok((json!({"mime":mime,"size":size,"bytes":size,"sha256":sha,"chunks":refs}),json!(spans.into_values().collect::<Vec<_>>())))
    }

    /// Reopen the exact bytes from the authenticated work checkpoint rather
    /// than silently replaying an expired transient specialist output.
    pub(in crate::native_session) fn verify_specialist_artifact(&self,work:&Work,descriptor:&Value,spans:&Value,b:&mut Budget<'_>)->Result<()>{
        let chunks=descriptor["chunks"].as_array().filter(|v|!v.is_empty()&&v.len()<=65536).ok_or("E_INTEGRITY: actual specialist chunks")?;
        let mut index=BTreeMap::new();
        for span in spans.as_array().ok_or("E_INTEGRITY: retained specialist spans")?{
            b.charge(1,0)?;let reference=&span["acquisitionCandidateSpan"];let pin=operative::field(reference,"nativeDigest")?;
            if span["kind"]!=ChunkKind::NATIVE.0||index.insert(pin,reference).is_some(){return Err("E_INTEGRITY: duplicate or invalid retained specialist span".into());}
        }
        let mut complete=Sha256::new();let mut size=0u64;
        for chunk in chunks{
            b.branch()?;let pin=operative::field(chunk,"chunk")?;Digest::from_str(pin)?;
            let reference=index.get(pin).ok_or("E_INTEGRITY: missing retained specialist span")?;
            let extent=chunk["bytes"].as_u64().ok_or("E_TYPE: specialist chunk extent")?;
            if chunk["kind"]!=ChunkKind::NATIVE.0||reference["bytes"]!=extent{return Err("E_INTEGRITY: retained specialist chunk extent".into());}
            let _buffer=self.reserve_external(extent.checked_mul(2).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: specialist verification workspace")?)?;
            let bytes=actual_span(&work.root.join(format!("candidate-span-{pin}")),reference,b)?;
            b.charge(extent,0)?;complete.update(&bytes);size=size.checked_add(extent).ok_or("E_LIMIT: complete specialist artifact extent")?;
        }
        if descriptor["size"]!=size||descriptor["bytes"]!=size||descriptor["sha256"]!=format!("{:x}",complete.finalize()){return Err("E_INTEGRITY: retained specialist resource no longer matches actual production".into());}
        Ok(())
    }

    pub(in crate::native_session) fn copy_corpus_assets(&self,work:&Work,native:&mut Value,admitted:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()> {
        let mut chunks=Vec::new();let mut copied=BTreeSet::new();let transfers=native["assetTransfers"].as_array().ok_or("E_TYPE: actual full-file asset transfers")?;
        for asset in transfers{
            let name=operative::field(asset,"name")?;let handle=&asset["resource"];let descriptor=&asset["descriptor"];
            let own=handle["namespace"]==self.source.namespace()&&handle["revision"]==self.source.revision();
            verify_asset_transfer_binding(admitted.get(name),asset,own)?;
            let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("resourceInfo");query["retention"]=json!("export");let info=self.query_metered(&query,b,cancel.clone())?;
            if info["namespace"]!=handle["namespace"]||info["revision"]!=handle["revision"]||info["info"]["size"]!=descriptor["bytes"]||info["info"]["sha256"]!=descriptor["sha256"]||info["info"]["chunks"]!=descriptor["chunks"]||descriptor.get("mime").is_some_and(|mime|mime!=&info["info"]["mime"]){return Err("E_STALE: actual constructed asset transfer changed".into());}
            let mut offset=0u64;let mut complete=Sha256::new();
            for reference in descriptor["chunks"].as_array().ok_or("E_TYPE: actual transfer chunks")?{
                let size=reference["bytes"].as_u64().filter(|n|*n>0&&*n<=b.limits.memory_bytes/32).ok_or("E_RESOURCE_EXHAUSTED: actual construction transfer span")?;
                let hash=operative::field(reference,"chunk")?;Digest::from_str(hash)?;
                if reference["kind"]!=ChunkKind::NATIVE.0{return Err("E_TYPE: actual native learned/media parameter bytes".into());}
                let _buffer=self.reserve_external(size.checked_mul(3).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained transfer span")?)?;
                let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;
                while (bytes.len()as u64)<size{
                    let start=offset+bytes.len()as u64;let end=(offset+size).min(start+(b.limits.memory_bytes/512).clamp(1,1<<20));
                    query["operation"]=json!("readResource");query["start"]=json!(start);query["end"]=json!(end);let result=self.query_metered(&query,b,cancel.clone())?;
                    if result["namespace"]!=handle["namespace"]||result["revision"]!=handle["revision"]||result["resource"]!=handle["object"]||result["sha256"]!=descriptor["sha256"]||result["start"]!=start||result["end"]!=end{return Err("E_STALE: actual acquired transfer read changed".into());}
                    let raw:Vec<u8>=serde_json::from_value(result["bytes"].get("nativeBytes").unwrap_or(&result["bytes"]).clone())?;
                    if raw.len()as u64!=end-start{return Err("E_INTEGRITY: acquired transfer extent".into());}bytes.extend_from_slice(&raw);
                }
                b.charge(size.checked_mul(3).ok_or("E_LIMIT: transfer digest work")?,0)?;
                if Digest::chunk(ChunkKind::NATIVE,&bytes).to_string()!=hash{return Err("E_INTEGRITY: transferred acquired chunk identity".into());}
                complete.update(&bytes);let sha=format!("{:x}",Sha256::digest(&bytes));let path=work.root.join(format!("candidate-span-{hash}"));
                if path.exists(){let reference=json!({"sha256":sha,"nativeDigest":hash,"bytes":size});if actual_span(&path,&reference,b)?!=bytes{return Err("E_INTEGRITY: retained construction span changed".into());}}
                else{work.admit_growth(size.checked_mul(2).ok_or("E_LIMIT: transfer staging storage")?,b)?;input_store::retain_output(b,size)?;operative::durable::create_immutable(&path,&bytes)?;}
                if copied.insert(hash.to_owned()){chunks.push(json!({"kind":ChunkKind::NATIVE.0,"acquisitionCandidateSpan":{"sha256":sha,"nativeDigest":hash,"bytes":size}}));}
                offset=offset.checked_add(size).ok_or("E_LIMIT: actual transfer offset")?;
            }
            if Some(offset)!=descriptor["bytes"].as_u64()||descriptor["sha256"]!=format!("{:x}",complete.finalize()){return Err("E_INTEGRITY: complete constructed asset byte coverage".into());}
        }
        let original=native["chunks"].as_array_mut().ok_or("E_TYPE: actual constructed closure chunks")?;
        if original.iter().any(|chunk|chunk.get("path").is_some()||chunk.get("acquisitionSpan").is_some()||chunk.get("acquisitionCandidateSpan").is_some()){
            return Err("E_PERMISSION: file-owned compiler cannot provide private host paths or acquired-span capabilities".into());
        }
        original.extend(chunks);native["assetTransfers"]=json!([]);Ok(())
    }

    /// Reopen the one explicitly selected document from the admitted original
    /// media roster. Prepared tensors and summaries never stand in for writing.
    fn corpus_authored_document(&self,objective:&Value,media:&Value,evidence:&Value,b:&mut Budget<'_>,
                               cancel:&Arc<AtomicBool>)->Result<Value>{
        let (asset,authority)=authored_corpus_asset(objective,media.as_object().ok_or("E_EVIDENCE: authored document media roster")?,
            evidence.as_array().ok_or("E_EVIDENCE: actual original evidence roster")?,b)?;
        let selected=operative::field(&objective["goals"],"authoredDocumentSha256")?;
        let handle=&asset["resource"];
        let descriptor=&asset["descriptor"];
        let size=descriptor["bytes"].as_u64().filter(|n|*n>0&&*n<=b.limits.memory_bytes/24&&
            *n<=b.limits.read_bytes.saturating_sub(b.read_bytes)).ok_or("E_RESOURCE_EXHAUSTED: exact written document allowance")?;
        let _bytes=self.reserve_external(size.checked_mul(6).ok_or("E_LIMIT: written document workspace")?)?;
        let mut query=handle.clone();query["id"]=handle["object"].clone();query["operation"]=json!("resourceInfo");
        query["retention"]=json!("export");
        let current=self.query_metered(&query,b,cancel.clone())?;
        let info=&current["info"];
        if current["namespace"]!=handle["namespace"]||current["revision"]!=handle["revision"]||
            info["sha256"]!=selected||info["size"]!=size||info["mime"]!=descriptor["mime"]||
            info["chunks"]!=descriptor["chunks"]{return Err("E_STALE: selected authored document changed".into());}
        let mut bytes=Vec::new();bytes.try_reserve_exact(usize::try_from(size)?)?;
        let block=(b.limits.memory_bytes/512).clamp(1,32<<10);
        while (bytes.len()as u64)<size{
            b.check()?;
            let start=bytes.len()as u64;let end=(start+block).min(size);
            query["operation"]=json!("readResource");query["start"]=json!(start);query["end"]=json!(end);
            let result=self.query_metered(&query,b,cancel.clone())?;
            if result["namespace"]!=handle["namespace"]||result["revision"]!=handle["revision"]||
                result["resource"]!=handle["object"]||result["sha256"]!=selected||
                result["start"]!=start||result["end"]!=end{return Err("E_STALE: authored original range changed".into());}
            let raw:Vec<u8>=serde_json::from_value(result["bytes"].get("nativeBytes").unwrap_or(&result["bytes"]).clone())?;
            if raw.len()as u64!=end-start{return Err("E_INTEGRITY: incomplete authored source range".into());}
            bytes.extend_from_slice(&raw);
        }
        let text=String::from_utf8(bytes)?;
        let count=text.chars().count();
        let original=json!({"observations":[{"selection":{"text":text,"start":0,
            "end":count,"units":"Unicode scalar positions"}}]});
        let authored=super::super::creator::creator_written_document(&original,info,b)?
            .ok_or("E_INTEGRITY: original authorship does not bind exact UTF-8 bytes")?;
        Ok(json!({"root":selected,"sha256":selected,"mime":info["mime"],"bytes":size,
            "rightsReceipt":authority["rightsReceipt"],"groups":authority["groups"],"provenance":authority["provenance"],
            "native":{"authoredWriting":authored,"observations":original["observations"],"epistemic":"inferred-from-observed-source",
                "perception":{"modality":"text","mode":"verified-original-byte-projection"},"claimsCanonicalTruth":false}}))
    }

    pub(super) fn assemble_corpus_candidate(&mut self,work:&Work,configuration:&Value,state:&mut Value,profile:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()> {
        let request=&state["request"];let operation=operative::field(request,"constructionOperation")?;let derivative=operative::field(request,"derivative")?;
        if profile["payload"]["data"]["portableProviderOperations"][derivative].as_array().is_none_or(|rows|!rows.iter().any(|name|name==operation)){
            return Err("E_PERMISSION: actual complete derivative compiler is not owned by File Creator".into());
        }
        let(_,enrollment)=self.corpus_enrollment(profile,operative::field(request,"acquisitionOperation")?,b)?;let proposal=super::corpus_acquisition::effective_proposal(state);let checked=self.admit_effective_corpus_proposal(configuration,profile,&enrollment,state,b)?;
        if state["acquisitionCheckpoint"]["step"]!=checked.recipe["steps"]||state["acquisition"]["result"]["complete"]!=true{return Err("E_INCOMPLETE: actual acquisition curriculum has not completed".into());}
        let(assets,graphs)=self.acquired_input(work,state,&checked.parameters,b,cancel)?;let mut media=state["mediaAssets"].clone();
        for value in media.as_object_mut().ok_or("E_TYPE: actual original source inputs")?.values_mut(){value["resource"]=scoped(&value["resource"],configuration)?;}
        let objective=&request["constructionObjective"];
        let written=derivative=="K02"&&objective["goals"]["writtenMethodology"]==true;
        let mut evidence=state["evidence"].clone();
        if written{
            let document=self.corpus_authored_document(objective,&media,&evidence,b,cancel)?;
            evidence.as_array_mut().ok_or("E_EVIDENCE: actual construction source context")?.push(document);
        }
        let mut inputs=json!({"objective":objective,"seed":request["seed"],"revision":self.source.revision(),
            "deterministic":true,"acquiredAssets":assets,"acquiredGraphs":graphs,"mediaAssets":media,
            "fittedKnowledge":state["fitting"].get("fittedKnowledge").cloned().unwrap_or(json!({})),
            "reconstruction":state.get("fitting").filter(|value|value.is_object()).cloned().unwrap_or(json!({}))});
        inputs["evidence"]=evidence;
        let retained=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: actual native full-file construction inputs")?;
        let _inputs=self.reserve_external(retained)?;let output=self.invoke_metered(&json!({"operation":operation,"revision":self.source.revision(),"inputs":inputs,"seed":super::direct_experience::authored_seed(&request["seed"])?}),b,cancel.clone())?;
        self.check_output_retention(&output["dependencies"],"export",cancel)?;
        if output["result"]["sourceRevision"]!=self.source.revision()||output["result"]["state"]!="unaccepted-native-closure"||output["result"]["canonicalWrite"]!=false||
            output["result"]["nativeCandidate"]["namespace"]!=request["namespace"]||output["result"]["nativeCandidate"]["derivative"]!=derivative||output["result"]["nativeCandidate"]["portableClosure"]!=true{
            return Err("E_INTEGRITY: actual full-file compiler changed target ownership or product state".into());
        }
        let mut native=output["result"]["nativeCandidate"].clone();
        if written{
            let intent=json!({"derivative":derivative,"objective":objective});
            super::super::creator::creator_require_written_policy(&intent,&native,&inputs["evidence"],b)?;
        }
        let emitted=native["assetTransfers"].as_array().ok_or("E_TYPE: actual constructed asset closure")?
            .iter().filter_map(|asset|asset["name"].as_str()).collect::<BTreeSet<_>>();
        if assets.as_object().ok_or("E_TYPE: actual new acquired inputs")?.keys().any(|name|!emitted.contains(name.as_str())){
            return Err("E_INCOMPLETE: actual complete derivative construction omitted a newly acquired operative parameter".into());
        }
        reconcile_graphs(&native,&graphs,&assets,b)?;
        self.creator_reconstruction_consumed(&native,state.get("fitting"),&state["evidence"],b)?;
        let mut admitted=assets.clone();for(name,value)in media.as_object().ok_or("E_TYPE: actual source media catalog")?{
            if admitted.as_object_mut().ok_or("E_TYPE: actual acquired input catalog")?.insert(name.clone(),value.clone()).is_some(){return Err("E_CONFLICT: original resource and acquired parameter identity collide".into());}
        }
        self.copy_corpus_assets(work,&mut native,&admitted,b,cancel)?;
        native["architectureAcquisition"]=json!({"sourceProposal":super::corpus_acquisition::effective_proposal(state),"actualGraphInputs":graphs,
            "nativeSteps":state["acquisitionCheckpoint"]["step"],"evidence":state["acquisitionCheckpoint"]["samples"],"numericalPolicy":state["acquisitionCheckpoint"]["numericalPolicy"],
            "actualCompilerReceipt":output["receipt"],"reconstruction":state["fitting"],"reconstructionReceipt":state["fittingReceipt"],
            "sourceEvidence":inputs["evidence"].take(),"initialEvidenceBindings":state["initialEvidenceBindings"],"independentAcceptance":"pending","canonicalWrite":false});
        if let Some(lineage)=state.get("incrementalLineage"){
            if native["discovery"].is_null(){native["discovery"]=json!({});}
            let discovery=native["discovery"].as_object_mut().ok_or("E_TYPE: native Artwork discovery")?;
            if discovery.insert("incrementalArtworkParent".into(),lineage.clone()).is_some(){return Err("E_INTEGRITY: native constructor supplied a false incremental ancestry".into());}
        }
        if let Some(lineage)=state.get("visualFoundationLineage"){
            if lineage["state"]=="compatible"&&lineage["transferCompleted"]!=true{return Err("E_INTEGRITY: visual donor initialization incomplete".into())}
            if native["discovery"].is_null(){native["discovery"]=json!({});}
            let discovery=native["discovery"].as_object_mut().ok_or("E_TYPE: actual visual foundation discovery")?;
            if discovery.insert("visualFoundationInitialization".into(),lineage.clone()).is_some(){return Err("E_INTEGRITY: false visual foundation ancestry supplied by constructor".into())}
        }
        state["candidate"]=native;Ok(())
    }
    pub(super) fn corpus_candidate(&self,work:&Work,state:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let size=crate::native_program::value_bytes(&state["candidate"],b.limits.memory_bytes,0)?;let _candidate=self.reserve_external(size.checked_mul(3).ok_or("E_LIMIT: actual candidate projection")?)?;
        let mut candidate=state["candidate"].clone();
        for chunk in candidate["chunks"].as_array_mut().ok_or("E_TYPE: actual constructed candidate chunks")?{
            if let Some(span)=chunk.get("acquisitionCandidateSpan"){
                let digest=operative::field(span,"nativeDigest")?;Digest::from_str(digest)?;let path=work.root.join(format!("candidate-span-{digest}"));
                actual_span(&path,span,b)?;
                *chunk=json!({"kind":ChunkKind::NATIVE.0,"path":path,"length":span["bytes"],"expectedSha256":span["sha256"],"expectedDigest":span["nativeDigest"],"hostMaterialized":true});
            }
        }
        if cancel.load(Ordering::Acquire){return Err("E_CANCELLED: native acquired candidate handoff".into());}
        let mut result=json!({"job":state["id"],"sourceRevision":state["baseline"],"derivative":state["request"]["derivative"],"nativeCandidate":candidate,
            "constructionObjective":state["request"]["constructionObjective"],"requestDigest":state["requestDigest"],
            "initialEvidenceBindings":state["initialEvidenceBindings"],
            "state":"unaccepted-native-closure","canonicalWrite":false,"acquisitionPerformed":true,"accepted":false,"qualityVerified":false,"sealedTruthConsumed":false});
        if let Some(pin)=e08_acquisition_lineage_pin(state,b)?{result["e08LineageCommitment"]=json!(pin);}
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
}

#[cfg(test)]
mod original_transfer_cases{
    use super::*;
    #[test]fn the_constructor_cannot_upgrade_a_frozen_parent_to_a_trainable_local_input(){
        let owner=json!({"origin":"asterion-developed","model":"owned","trainable":false});
        let mut changed=owner.clone();changed["trainable"]=json!(true);
        assert!(verify_asset_transfer_binding(Some(&owner),&owner,false).is_ok());
        assert!(verify_asset_transfer_binding(Some(&owner),&changed,false).is_err());
    }
    #[test]fn matching_payload_does_not_authorize_relabelling_the_original_or_its_rights(){
        let own=json!({"resource":{"namespace":"creator","revision":"exact","object":"depth"},"descriptor":{"bytes":3,"sha256":"exact","mime":"image/png"},
            "origin":"observed-input","state":"materialized-evidence","claimsCanonicalTruth":false,"evidence":["exact"],
            "canonicalAssetId":"calibrated-depth","rightsReceipt":"train-only","memoryRights":{"learn":true,"remember":false},
            "provenance":{"sources":["exact"]},"groups":["frozen-camera"]});
        assert!(verify_asset_transfer_binding(Some(&own),&own,true).is_ok());
        assert!(verify_asset_transfer_binding(None,&own,true).is_err());
        for field in ["canonicalAssetId","rightsReceipt","memoryRights","provenance","groups","claimsCanonicalTruth","origin"]{
            let mut changed=own.clone();changed[field]=json!("changed");
            assert!(verify_asset_transfer_binding(Some(&own),&changed,true).is_err());
        }
        let mut changed=own.clone();changed["descriptor"]["mime"]=json!("image/jpeg");
        assert!(verify_asset_transfer_binding(Some(&own),&changed,true).is_err());
    }
}

#[cfg(test)]
mod authored_document_tests{
    use super::*;
    #[test]
    fn written_document_must_be_an_exact_original_with_one_retained_right() -> Result<()> {
        let signal=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&signal);
        let sha="a".repeat(64);
        let objective=json!({"goals":{"writtenMethodology":true,"authoredDocumentSha256":sha}});
        let document=json!({"origin":"observed-input","descriptor":{"sha256":sha,"mime":"text/plain"}});
        let media=json!({"one":document});
        let grant=json!({"rightsReceipt":"owner-scope","provenance":{"nativeAcquisition":{"sources":[sha]}}});
        let rows=[grant.clone()];
        assert_eq!(authored_corpus_asset(&objective,media.as_object().unwrap(),&rows,&mut b)?.0,&document);
        assert!(authored_corpus_asset(&objective,media.as_object().unwrap(),&[],&mut b).is_err());
        let mut other=grant.clone();other["rightsReceipt"]=json!("another-scope");
        assert!(authored_corpus_asset(&objective,media.as_object().unwrap(),&[grant,other],&mut b).is_err());
        Ok(())
    }
}
