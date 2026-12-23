//! Bounded independent inspection of an actually acquired Nexus original.
//! This attests native/source bytes and the signed action provenance only;
//! canonical admission, learning and empirical quality are separate gates.
use crate::{native_session::NativeSession,operative::{self,Budget,Snapshot},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::io::Read;

impl NativeSession {
    pub(crate) fn nexus_receipt(&self,q:&Value,budget:&mut Budget<'_>)->Result<Value>{
        let id=operative::field(q,"id")?;
        let expected=operative::field(q,"sourceSha256")?;
        let size=q["sourceBytes"].as_u64().filter(|n|*n>0).ok_or("E_TYPE: original extent")?;
        let request=operative::field(q,"requestId")?;
        let caller=operative::field(q,"callerPackage")?;
        let signer=operative::field(q,"callerSigner")?;
        let mime=operative::field(q,"mime")?;
        if expected.len()!=64||signer.len()!=64||request.len()!=36||
            !expected.bytes().chain(signer.bytes()).all(|b|b.is_ascii_digit()||matches!(b,b'a'..=b'f')){
            return Err("E_TYPE: exact original receipt binding".into());
        }
        let record=self.source.record("objects",id,budget)?.ok_or("E_EVIDENCE: original evidence absent")?;
        let payload=&record["payload"];let source=&payload["source"];
        if record["id"]!=id||record["type"]!="evidence:nexus-original"||
            payload["origin"]!="empirically_observed"||payload["verificationState"]!="byte-verified"||
            payload["sha256"]!=expected||payload["size"]!=size||payload["mime"]!=mime||
            source["authority"]!="Nexus"||source["asset"]!=expected||source["request"]!=request||
            source["callerPackage"]!=caller||source["callerSigner"]!=signer||
            source["contractVersion"]!="asterion.asset-action.v1"||source["sourceKind"]!="NEXUS"{
            return Err("E_EVIDENCE: signed original provenance differs from approved action".into());
        }
        let retained=crate::native_program::value_bytes(&record,budget.limits.memory_bytes,0)?;
        budget.limits.memory_bytes=budget.limits.memory_bytes.checked_sub(retained)
            .filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: original receipt projection")?;
        let mut file=std::fs::File::open(&self.path)?;
        let metadata=file.metadata()?;let file_bytes=metadata.len();
        let maximum=q["maximumFileBytes"].as_u64().filter(|n|*n>0).ok_or("E_PERMISSION: output byte grant")?;
        if !metadata.is_file()||file_bytes==0||file_bytes>maximum||size.checked_add(file_bytes).and_then(|bytes|bytes.checked_add(1)).is_none_or(|bytes|bytes>budget.limits.read_bytes.saturating_sub(budget.read_bytes)){
            return Err("E_RESOURCE_EXHAUSTED: original and native output inspection extent".into());
        }
        let block=(1u64<<20).min(budget.limits.memory_bytes/32).min(budget.limits.output_bytes);
        if block<4096{return Err("E_RESOURCE_EXHAUSTED: receipt streaming buffer".into());}
        let mut offset=0u64;let mut original=Sha256::new();
        while offset<size{
            budget.check()?;let end=offset.saturating_add(block).min(size);
            let bytes=self.resource_bounded(id,offset,end,budget)?;
            if bytes.len()as u64!=end-offset{return Err("E_INTEGRITY: original native range".into());}
            budget.charge((end-offset).div_ceil(64)+1,0)?;original.update(&bytes);offset=end;
        }
        if format!("{:x}",original.finalize())!=expected{return Err("E_INTEGRITY: original native content digest".into());}
        let mut buffer=vec![0u8;usize::try_from(block)?];let mut actual=0u64;let mut digest=Sha256::new();
        loop{
            budget.check()?;let remaining=file_bytes.saturating_sub(actual);
            if remaining==0{budget.charge(1,1)?;let mut extra=[0u8;1];if file.read(&mut extra)?!=0{return Err("E_STALE: native output grew".into());}break;}
            let count=usize::try_from(remaining.min(block))?;
            budget.charge((count as u64).div_ceil(64)+1,count as u64)?;
            file.read_exact(&mut buffer[..count])?;digest.update(&buffer[..count]);actual+=count as u64;
        }
        let after=file.metadata()?;
        if after.len()!=file_bytes||after.modified()?!=metadata.modified()?{return Err("E_STALE: native output changed during receipt inspection".into());}
        let result=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),"profile":self.source.reader.manifest().manifest.profile.map(|p|p.to_string()),
            "evidenceObject":id,"sourceSha256":expected,"sourceBytes":size,"requestId":request,
            "sha256":format!("{:x}",digest.finalize()),"bytes":actual,
            "verificationScope":"original-bytes-signed-provenance-and-native-output-bytes","empiricalReleaseVerified":false});
        budget.output(&result)?;let mut result=result;result["budget"]=budget.receipt();Ok(result)
    }
}
