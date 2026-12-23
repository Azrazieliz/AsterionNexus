//! Deferred clip authority and shared-cost falsification; source only in the
//! Checkpoint 19 code-only phase. Fixed keys below are conformance inputs.
use asterion_store::{Result,operative::{self,NativeHandle,leases::{Lease,LeaseBook,Selector}}};
use ed25519_dalek::{Signer,SigningKey,Signature};
use serde_json::{json,Value};
use std::collections::BTreeSet;

fn root()->Lease{Lease{id:"grant".into(),namespace:"source".into(),revision:"immutable-source-revision".into(),
    caller:"consumer".into(),purpose:"native conformance".into(),operations:BTreeSet::from(["query".into(),"invoke".into()]),
    selectors:vec![Selector{object:"object".into(),path:"/payload/identity".into()}],effects:BTreeSet::new(),
    not_before:10,expires:100,cost:1000,retention:BTreeSet::from(["local".into(),"export".into()]),delegate:true,
    epoch:4,parent:None,issuer:"source".into()}}
fn admit(book:&mut LeaseBook,lease:Lease,key:&SigningKey)->Result<()>{
    let body=lease.body()?;let digest=operative::digest("lease-authority",&body)?;
    let proof=json!(key.sign(digest.as_bytes()).to_bytes().to_vec());
    book.admit(lease,&proof,|body,proof|{
        let digest=operative::digest("lease-authority",body)?;
        let bytes:Vec<u8>=serde_json::from_value(proof.clone())?;
        key.verifying_key().verify_strict(digest.as_bytes(),&Signature::from_slice(&bytes)?)?;Ok(digest)
    })
}
#[test]
fn sibling_reservations_cannot_overspend_and_settle_actual_work()->Result<()>{
    let key=SigningKey::from_bytes(&[61;32]);let mut book=LeaseBook::default();let parent=root();admit(&mut book,parent.clone(),&key)?;
    let mut child=parent.clone();child.id="child-a".into();child.caller="worker-a".into();child.issuer="consumer".into();child.cost=700;
    let child=parent.attenuate(child)?;admit(&mut book,child.clone(),&key)?;
    let mut sibling=child;sibling.id="child-b".into();sibling.caller="worker-b".into();admit(&mut book,sibling,&key)?;
    let first=book.reserve_cost("child-a","worker-a","invoke",20,700)?;
    assert!(book.reserve_cost("child-b","worker-b","invoke",20,400).is_err());
    book.settle(first.token,125)?;
    assert_eq!(book.usage("grant")?["spent"],125);assert_eq!(book.usage("grant")?["reserved"],0);
    let second=book.reserve_cost("child-b","worker-b","invoke",20,700)?;book.settle(second.token,500)?;
    assert_eq!(book.usage("grant")?["spent"],625);
    assert!(book.settle(first.token,0).is_err());assert!(book.reserve_cost("grant","consumer","query",20,376).is_err());
    Ok(())
}
#[test]
fn revoked_parent_invalidates_descendants_and_captured_handles()->Result<()>{
    let key=SigningKey::from_bytes(&[62;32]);let mut book=LeaseBook::default();let parent=root();admit(&mut book,parent.clone(),&key)?;
    let mut child=parent.clone();child.id="child".into();child.caller="worker".into();child.issuer="consumer".into();
    let child=parent.attenuate(child)?;admit(&mut book,child.clone(),&key)?;
    let handle=NativeHandle{namespace:child.namespace.clone(),revision:child.revision.clone(),object:"object".into(),native_type:"identity".into(),
        lease:child.id.clone(),lease_epoch:child.epoch,generation:book.generation(),selector:"/payload/identity/mark".into()};
    book.validate_handle(&handle,"worker",20)?;let active=book.reserve_cost("child","worker","invoke",20,200)?;
    book.revoke("grant","source")?;
    assert!(book.validate_handle(&handle,"worker",20).is_err());assert!(book.authorize("child","worker","invoke",20).is_err());
    // Accounting remains possible after revocation, without permitting output.
    book.settle(active.token,80)?;assert_eq!(book.usage("grant")?["spent"],80);
    admit(&mut book,parent,&key)?;assert!(book.authorize("grant","consumer","query",20).is_err());
    Ok(())
}
#[test]
fn scope_prefix_expiry_epoch_and_signature_are_independent_checks()->Result<()>{
    let key=SigningKey::from_bytes(&[63;32]);let mut book=LeaseBook::default();let lease=root();admit(&mut book,lease.clone(),&key)?;
    lease.select("object","/payload/identity/eye")?;
    assert!(lease.select("object","/payload/identityOther").is_err());assert!(lease.select("different","").is_err());
    assert!(book.authorize("grant","consumer","query",9).is_err());assert!(book.authorize("grant","consumer","query",100).is_err());
    let mut elevated=lease.clone();elevated.id="elevated".into();elevated.issuer="consumer".into();elevated.retention.insert("share".into());
    assert!(lease.attenuate(elevated).is_err());
    let forged=key.sign(b"not-the-exact-lease-body").to_bytes();
    assert!(book.admit(lease,&json!(forged.to_vec()),|body,proof:&Value|{
        let bytes:Vec<u8>=serde_json::from_value(proof.clone())?;let digest=operative::digest("lease-authority",body)?;
        key.verifying_key().verify_strict(digest.as_bytes(),&Signature::from_slice(&bytes)?)?;Ok(digest)
    }).is_err());Ok(())
}
