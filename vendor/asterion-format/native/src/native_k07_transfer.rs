//! Independent authority for the installed half of the K07 transfer.
//! The publisher cannot attest its own semantic reconciliation. Host-only
//! inputs bind the exact raw archive, actual installed evidence streams and
//! verified native staging revision; a package expression cannot set them.
use super::*;

const DOMAIN:&str="k07-independent-source-reconciliation/1";
const RECOVERY_DOMAIN:&str="k07-independent-recovery-reconciliation/1";
pub(super) fn digest_field(value:&Value,key:&str)->Result<()>{
    let text=operative::field(value,key)?;
    if text.len()!=64||!text.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){
        return Err("E_EVIDENCE: exact retained K07 source digest required".into());
    }
    Ok(())
}

fn independent(envelope:&Value,issuer:&str,namespace:&str,signer:[u8;32],
               trust:&TrustedKeys,b:&mut Budget<'_>)->Result<()>{
    let body=&envelope["body"];
    let editor=NamespaceId::from_str(namespace)?;
    let reviewer=NamespaceId::from_str(issuer)?;
    let key=decode_hex::<32>(operative::field(&envelope["proof"],"publicKey")?)?;
    if reviewer==editor||key==signer||trust.keys.get(&editor).is_some_and(|keys|keys.contains(&key))||
        body["issuer"]!=issuer||body["reviewEpoch"].as_u64().is_none_or(|epoch|
            epoch<trust.minimum_epoch.get(&reviewer).copied().unwrap_or(0)){
        return Err("E_AUTHORITY: current separately enrolled K07 reconciliation reviewer required".into());
    }
    let bytes=crate::native_program::value_bytes(envelope,b.limits.memory_bytes/32,0)?;
    b.charge(bytes.checked_mul(8).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: K07 review work")?,0)?;
    Ok(())
}

pub(super) fn review(host:&Value,stage:&Value,namespace:&str,head:&str,signer:[u8;32],
                      trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let envelope=&host["installedReview"];
    let body=&envelope["body"];
    let pinned=&host["installedEvidence"];
    let issuer=operative::field(host,"reviewAuthority")?;
    independent(envelope,issuer,namespace,signer,trust,b)?;
    if body["schema"]!="asterion.k07-installed-review/1"||body["namespace"]!=namespace||
        body["baseline"]!=host["baseline"]||body["baseline"]!=stage["preMigrationRevision"]||
        body["readyRevision"]!=head||stage["phase"]!="ready"||body["source"]!=stage["source"]||
        body["source"]!=host["source"]||stage["projectionChain"]!=body["source"]["projectionChain"]||
        stage["sourceHeaderDigest"]!=body["source"]["headerDigest"]||
        stage["nextOrdinal"]!=body["source"]["entryCount"]||stage["verified"].as_u64().unwrap_or(0)==0||
        body["installedEvidence"]!=*pinned||pinned["schema"]!="nexus-k07-source-binding/1"||
        pinned["archiveMemberCount"]!=stage["legacySourceCount"]||
        pinned["rawPopulation"]!=stage["legacyRawRowCount"]||pinned["rawPopulation"]!=stage["legacyConsumedRowCount"]||
        pinned["rawPopulation"].as_u64().unwrap_or(0)==0||pinned["installedRowCount"].as_u64().unwrap_or(0)==0||
        pinned["completeInstalledScope"]!=true||pinned["completeArchiveScope"]!=true||
        pinned["installedSources"]!=json!(["Fusion","ImportedKnowledge","NexusRegistry","NexusSourceEvidence"]){
        return Err("E_STALE: installed K07 review does not cover this exact ready stage and source evidence".into());
    }
    for field in ["archiveReceiptSha256","identityComparisonSha256","installedReceiptSha256",
                  "installedContentSha256","installedComparisonSha256","writerScopeSha256"]{
        digest_field(pinned,field)?;
    }
    digest_field(body,"resolutionLedgerSha256")?;
    if body["decision"]!="accept-exact-population"||body["unresolved"]!=0||
        body["preserved"]!=json!(["identifiers","aliases","relationships","provenance","taxonomy-semantics",
            "canonical-counters","owner-ratings","owner-decisions","recoverable-originals"])||
        body["reviewedDiscrepancies"]!=pinned["discrepancies"]||pinned["discrepancies"].as_u64().is_none(){
        return Err("E_EVIDENCE: independent resolution of the complete source population required".into());
    }
    let fingerprint=verify_statement(trust,issuer,DOMAIN,body,&envelope["proof"])?;
    let freeze=operative::digest("k07-installed-writer-freeze/1",&json!({"review":fingerprint,
        "readyRevision":head,"scope":pinned["writerScopeSha256"]}))?;
    Ok(json!({"schema":"asterion.k07-verified-transfer/1","reviewDigest":fingerprint,
        "readyRevision":head,"issuer":issuer,"freezeReceipt":freeze,"review":envelope}))
}

/// Reopening a stopped writer is not a second migration. Require a new
/// independent reconciliation of the *stopped* head, never a replay of the
/// previous installed review or an opaque receipt selected by the publisher.
/// This check also runs at publication; preflight alone cannot lift a hold.
pub(super) fn recovery(host:&Value,state:&Value,namespace:&str,head:&str,
                       signer:[u8;32],trust:&TrustedKeys,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let (operation,activation,retained,receipt)=match state["mode"].as_str(){
        Some("recovery-read-only")=>("resume-native",state,&state["recovery"]["frozenFromRevision"],&state["recovery"]["receipt"]),
        Some("rollback-read-only") if state["localWritesEnabled"]==false&&state["activation"]["mode"]=="local-k07"=>
            ("reactivate",&state["activation"],&state["activatedRevision"],&state["activatedRevision"]),
        _=>return Err("E_CONFLICT: signed K07 recovery hold or immediate rollback required".into()),
    };
    let review=&activation["installedReview"];
    let issuer=operative::field(host,"reviewAuthority")?;
    let envelope=&host["recoveryReview"];
    let body=&envelope["body"];
    independent(envelope,issuer,namespace,signer,trust,b)?;
    for key in ["retainedRevision","recoveryReceipt","freezeReceipt","reviewDigest","reconciliationLedgerSha256"]{
        digest_field(body,key)?;
    }
    if state["legacyWritesEnabled"]!=false||activation["legacyWritesEnabled"]!=false||
        review["schema"]!="asterion.k07-verified-transfer/1"||review["issuer"]!=issuer||
        review["readyRevision"]!=activation["activationParent"]||review["freezeReceipt"]!=activation["freezeReceipt"]||
        activation["source"]!=host["source"]||activation["preMigrationRevision"]!=host["baseline"]||
        body["schema"]!="asterion.k07-recovery-review/1"||body["namespace"]!=namespace||
        body["operation"]!=operation||body["revision"]!=head||body["retainedRevision"]!=*retained||
        body["recoveryReceipt"]!=*receipt||body["freezeReceipt"]!=activation["freezeReceipt"]||
        body["reviewDigest"]!=review["reviewDigest"]||body["decision"]!="restore-exact-native-writer"||
        body["legacyWritesEnabled"]!=false||body["unresolved"]!=0||
        body["reviewEpoch"].as_u64().ok_or("E_SCHEMA: K07 recovery review epoch")? <
            review["review"]["body"]["reviewEpoch"].as_u64().ok_or("E_INTEGRITY: initial K07 review epoch")?{
        return Err("E_EVIDENCE: exact retained writer, stopped revision and independent K07 recovery review required".into());
    }
    let fingerprint=verify_statement(trust,issuer,RECOVERY_DOMAIN,body,&envelope["proof"])?;
    Ok(json!({"schema":"asterion.k07-verified-recovery/1","issuer":issuer,"revision":head,"operation":operation,
        "retainedRevision":retained,"freezeReceipt":activation["freezeReceipt"],"recoveryReceipt":receipt,
        "reconciliationReceipt":fingerprint,"review":envelope}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use ed25519_dalek::{Signer,SigningKey};
    fn hex(bytes:&[u8])->String{bytes.iter().map(|b|format!("{b:02x}")).collect()}
    #[test]
    fn exact_independent_reconciliation_cannot_be_substituted_or_self_signed()->Result<()>{
        let owner=NamespaceId::mint()?;
        let issuer=NamespaceId::mint()?;
        let editor=SigningKey::from_bytes(&[1;32]);
        let reviewer=SigningKey::from_bytes(&[2;32]);
        let mut trust=TrustedKeys::default();
        trust.keys.insert(owner,BTreeSet::from([editor.verifying_key().to_bytes()]));
        trust.keys.insert(issuer,BTreeSet::from([reviewer.verifying_key().to_bytes()]));
        let digest="ab".repeat(32);
        let source=json!({"entryCount":50,"headerDigest":digest,"projectionChain":digest});
        let stage=json!({"phase":"ready","source":source,"projectionChain":digest,"sourceHeaderDigest":digest,
            "preMigrationRevision":"base","verified":51,"nextOrdinal":50,
            "legacySourceCount":3,"legacyRawRowCount":60,"legacyConsumedRowCount":60});
        let pinned=json!({"schema":"nexus-k07-source-binding/1","archiveMemberCount":3,"rawPopulation":60,
            "installedRowCount":98,"completeInstalledScope":true,"completeArchiveScope":true,"discrepancies":1,
            "installedSources":["Fusion","ImportedKnowledge","NexusRegistry","NexusSourceEvidence"],
            "archiveReceiptSha256":digest,"identityComparisonSha256":digest,"installedReceiptSha256":digest,
            "installedContentSha256":digest,"installedComparisonSha256":digest,"writerScopeSha256":digest});
        let body=json!({"schema":"asterion.k07-installed-review/1","namespace":owner.to_string(),
            "issuer":issuer.to_string(),"reviewEpoch":1,"baseline":"base","readyRevision":"ready",
            "source":source,"installedEvidence":pinned,"resolutionLedgerSha256":digest,
            "decision":"accept-exact-population","unresolved":0,"reviewedDiscrepancies":1,
            "preserved":["identifiers","aliases","relationships","provenance","taxonomy-semantics",
            "canonical-counters","owner-ratings","owner-decisions","recoverable-originals"]});
        let signature=reviewer.sign(operative::digest(DOMAIN,&body)?.as_bytes());
        let host=json!({"installedReview":{"body":body,"proof":{"publicKey":hex(&reviewer.verifying_key().to_bytes()),
            "signature":hex(&signature.to_bytes())}},"installedEvidence":pinned,"reviewAuthority":issuer.to_string(),
            "baseline":"base","source":source});
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits{work:10_000_000,..Default::default()},&cancel);
        let n=owner.to_string();let editor=editor.verifying_key().to_bytes();
        assert_eq!(review(&host,&stage,&n,"ready",editor,&trust,&mut budget)?["issuer"],issuer.to_string());
        assert!(review(&host,&stage,&n,"other",editor,&trust,&mut budget).is_err());
        let mut changed=host.clone();
        changed["installedEvidence"]["installedContentSha256"]=json!("ef".repeat(32));
        assert!(review(&changed,&stage,&n,"ready",editor,&trust,&mut budget).is_err());
        changed=host.clone();changed["installedReview"]["body"]["resolutionLedgerSha256"]=json!("cd".repeat(32));
        assert!(review(&changed,&stage,&n,"ready",editor,&trust,&mut budget).is_err());
        let verified=review(&host,&stage,&n,"ready",editor,&trust,&mut budget)?;
        let head="cd".repeat(32);
        let hold=json!({"mode":"recovery-read-only","recovery":{"frozenFromRevision":digest,"receipt":digest},
            "source":source,"preMigrationRevision":"base","installedReview":verified,"activationParent":"ready",
            "freezeReceipt":verified["freezeReceipt"],"legacyWritesEnabled":false});
        let confirmation=json!({"schema":"asterion.k07-recovery-review/1","issuer":issuer.to_string(),
            "namespace":n,"operation":"resume-native","revision":head,"retainedRevision":digest,
            "recoveryReceipt":digest,"freezeReceipt":verified["freezeReceipt"],"reviewDigest":verified["reviewDigest"],
            "reconciliationLedgerSha256":digest,"decision":"restore-exact-native-writer",
            "legacyWritesEnabled":false,"unresolved":0,"reviewEpoch":2});
        let signature=reviewer.sign(operative::digest(RECOVERY_DOMAIN,&confirmation)?.as_bytes());
        let mut request=host.clone();
        request["recoveryReview"]=json!({"body":confirmation,"proof":{"publicKey":hex(&reviewer.verifying_key().to_bytes()),
            "signature":hex(&signature.to_bytes())}});
        assert_eq!(recovery(&request,&hold,&n,&head,editor,&trust,&mut budget)?["operation"],"resume-native");
        assert!(recovery(&request,&hold,&n,&digest,editor,&trust,&mut budget).is_err());
        assert!(recovery(&host,&hold,&n,&head,editor,&trust,&mut budget).is_err());
        let mut activated=hold.clone();activated["mode"]=json!("local-k07");
        let rollback=json!({"mode":"rollback-read-only","activation":activated,"activatedRevision":digest,
            "legacyWritesEnabled":false,"localWritesEnabled":false});
        assert!(recovery(&request,&rollback,&n,&head,editor,&trust,&mut budget).is_err());
        request["recoveryReview"]["body"]["operation"]=json!("reactivate");
        assert!(recovery(&request,&rollback,&n,&head,editor,&trust,&mut budget).is_err());
        let signature=reviewer.sign(operative::digest(RECOVERY_DOMAIN,&request["recoveryReview"]["body"])?.as_bytes());
        request["recoveryReview"]["proof"]["signature"]=json!(hex(&signature.to_bytes()));
        assert_eq!(recovery(&request,&rollback,&n,&head,editor,&trust,&mut budget)?["operation"],"reactivate");
        trust.keys.get_mut(&owner).unwrap().insert(reviewer.verifying_key().to_bytes());
        assert!(recovery(&request,&rollback,&n,&head,editor,&trust,&mut budget).is_err());
        assert!(review(&host,&stage,&n,"ready",editor,&trust,&mut budget).is_err());
        Ok(())
    }
}
