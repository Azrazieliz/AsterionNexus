//! Deferred byte/provenance receipt fixtures. These synthetic neutral files do
//! not stand in for Nexus permissions, actual corpus acquisition or empirical
//! product acceptance. No fixture has run during the source-only phase.
use asterion_store::{native_session::{NativeSession,native_value},operative::Limits,neutral::{cbor,ChunkKind,ChunkWrite,
    container::{Writer,ReadLimits,Codec},identity::{NamespaceId,SemanticId,Genesis,RevisionManifest,SignedManifest,AuthorityScope,TrustedKeys},merkle::MerkleMap},Result};
use ed25519_dalek::SigningKey;
use serde_json::{json,Value};
use sha2::{Sha256,Digest};
use std::{collections::BTreeSet,path::Path,sync::{Arc,atomic::AtomicBool}};

// A signed native open meters separate trust/manifest signature checks.
// Match NativeSession::opening_limits' existing signed-open work allowance;
// the byte, memory, output, depth and branch grants stay deliberately bounded.
fn limits()->Limits{Limits{work:100_000_000,read_bytes:32<<20,output_bytes:2<<20,memory_bytes:64<<20,depth:128,branches:100_000}}
fn fixture(path:&Path,wrong_digest:bool)->Result<(Value,Value)>{
    let key=SigningKey::from_bytes(&[19;32]);let namespace=NamespaceId([1,1,1,1,1,1,0x41,1,0x81,1,1,1,1,1,1,1]);
    let id=SemanticId{namespace,local:[2,2,2,2,2,2,0x42,2,0x82,2,2,2,2,2,2,2]};let genesis=Genesis::bind(namespace,"synthetic-nexus-receipt-fixture",&key)?;
    let original=(0..100_000).map(|i|(i%251)as u8).collect::<Vec<_>>();let source_hash=if wrong_digest{"00".repeat(32)}else{format!("{:x}",Sha256::digest(&original))};
    let request="11111111-1111-4111-8111-111111111111";let signer="17".repeat(32);
    let mut writer=Writer::create(path,ReadLimits::default())?;let genesis_hash=writer.put(ChunkKind::AUTHORITY,&genesis.bytes()?)?;
    let chunk=writer.put_chunk(ChunkKind::NATIVE,&original,Codec::Raw)?;
    let record=json!({"id":id.to_string(),"kind":"Object","type":"evidence:nexus-original","authority":namespace.to_string(),"payload":{
        "mime":"application/octet-stream","size":original.len(),"sha256":source_hash,"chunks":[{"chunk":chunk.digest.to_string(),"kind":ChunkKind::NATIVE.0,"bytes":original.len()}],
        "origin":"empirically_observed","verificationState":"byte-verified","source":{"authority":"Nexus","asset":source_hash,"request":request,
            "callerPackage":"org.asterion.fixture.nexus","callerSigner":signer,"contractVersion":"asterion.asset-action.v1","sourceKind":"NEXUS"}}});
    let record=writer.put(ChunkKind::OBJECT,&cbor::encode(&native_value(&record)?,Default::default())?)?;
    let map=MerkleMap::default().insert(&mut writer,&id.key(),record)?;let mut manifest=RevisionManifest::new(namespace,genesis_hash,None)?;
    manifest.semantic_roots.insert("objects".into(),map.root.ok_or("fixture root")?);manifest.evidence_roots.insert(chunk.digest);
    let mut trust=TrustedKeys::default();trust.keys.insert(namespace,BTreeSet::from([key.verifying_key().to_bytes()]));
    writer.commit(SignedManifest::sign(manifest,AuthorityScope::publication(namespace,0),&key)?,|m|trust.authorize(m),&AtomicBool::new(false))?;
    let key_hex=key.verifying_key().to_bytes().iter().map(|b|format!("{b:02x}")).collect::<String>();
    let mut keys=serde_json::Map::new();keys.insert(namespace.to_string(),json!([key_hex]));let options=json!({"trustedKeys":keys,"budget":limits()});
    let query=json!({"method":"nativeNexusReceipt","id":id.to_string(),"sourceSha256":source_hash,"sourceBytes":original.len(),"requestId":request,
        "callerPackage":"org.asterion.fixture.nexus","callerSigner":signer,"mime":"application/octet-stream","maximumFileBytes":16<<20});
    Ok((options,query))
}

#[test]
fn receipt_hashes_actual_original_and_output_under_one_budget()->Result<()>{
    let directory=tempfile::tempdir()?;let path=directory.path().join("receipt.asterion");let(options,query)=fixture(&path,false)?;
    // The superseded fixture's work grant must still be refused, rather
    // than bypassing signed-opening metering to make this regression pass.
    let mut low=options.clone();let mut bounded=limits();bounded.work=10_000_000;low["budget"]=serde_json::to_value(bounded)?;
    match NativeSession::open(&path,&low){
        Ok(_)=>panic!("signed opening unexpectedly exceeded its work grant"),
        Err(e)=>assert!(e.to_string().contains("E_RESOURCE_EXHAUSTED"),"{e}"),
    }
    let mut session=NativeSession::open(&path,&options)?;let result=session.request(&query,Arc::new(AtomicBool::new(false)))?;
    let output=std::fs::read(&path)?;assert_eq!(result["sha256"],format!("{:x}",Sha256::digest(&output)));assert_eq!(result["bytes"],output.len());
    assert_eq!(result["sourceSha256"],query["sourceSha256"]);assert_eq!(result["requestId"],query["requestId"]);
    assert_eq!(result["empiricalReleaseVerified"],false);assert!(result["budget"]["readBytes"].as_u64().ok_or("read receipt")?>output.len()as u64);
    Ok(())
}
#[test]
fn caller_request_metadata_cannot_substitute_for_original_bytes()->Result<()>{
    let directory=tempfile::tempdir()?;let path=directory.path().join("receipt.asterion");let(options,query)=fixture(&path,false)?;let mut session=NativeSession::open(&path,&options)?;
    for(field,changed)in [("requestId",json!("22222222-2222-4222-8222-222222222222")),("callerSigner",json!("ab".repeat(32))),("sourceBytes",json!(100_001))]{
        let mut altered=query.clone();altered[field]=changed;assert!(session.request(&altered,Arc::new(AtomicBool::new(false))).unwrap_err().to_string().contains("E_EVIDENCE"));
    }
    let forged=directory.path().join("wrong-digest.asterion");let(options,query)=fixture(&forged,true)?;let mut session=NativeSession::open(&forged,&options)?;
    assert!(session.request(&query,Arc::new(AtomicBool::new(false))).unwrap_err().to_string().contains("E_INTEGRITY"));Ok(())
}
#[test]
fn receipt_inspection_cannot_reset_its_total_read_grant_between_ranges()->Result<()>{
    let directory=tempfile::tempdir()?;let path=directory.path().join("receipt.asterion");let(options,mut query)=fixture(&path,false)?;let mut session=NativeSession::open(&path,&options)?;
    let mut bounded=limits();bounded.read_bytes=std::fs::metadata(&path)?.len()+99_999;query["budget"]=serde_json::to_value(bounded)?;
    assert!(session.request(&query,Arc::new(AtomicBool::new(false))).unwrap_err().to_string().contains("E_RESOURCE_EXHAUSTED"));
    assert!(session.request(&query,Arc::new(AtomicBool::new(true))).is_err());Ok(())
}
