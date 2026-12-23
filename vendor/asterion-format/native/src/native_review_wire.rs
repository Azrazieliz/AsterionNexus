//! Only the already signed competence/diagnosis checks may use this
//! segmented transport. It is not a new host operation. In particular it
//! never maps a caller path, opens an FD or dispatches a nested mechanism.
use super::*;

pub(crate) const PAGE:usize=32768;
const MAX:usize=64<<20; // existing host JSON parser ABI

fn shape(bytes:&[u8],q:&Value,revision:&str)->Result<()>{
    let (field,kind)=match q["method"].as_str(){
        Some("nativeCompetenceReview")=>("certificate","asterion.competence-profile/1"),
        Some("nativeLearningDiagnosisReview")=>("diagnosis","asterion.learning-diagnosis/1"),
        _=>return Err("E_PERMISSION: only independent statement verification".into())
    };
    if bytes.is_empty()||bytes.len()>MAX||q["expected"]!=revision||
        !q["maximumReplyBytes"].as_u64().is_some_and(|v|v>0&&v<=MAX as u64)||
        q.as_object().is_none_or(|fields|fields.keys().any(|k|
            !matches!(k.as_str(),"expected"|"method"|"maximumReplyBytes")&&k!=field&&
            !(field=="certificate"&&k=="predecessorCertificate")))||
        q[field]["body"]["schema"]!=kind||q[field]["body"]["contract"]["candidate"]!=revision||
        q.get("predecessorCertificate").is_some_and(|prior|prior["body"]["schema"]!="asterion.competence-profile/1"){
        return Err("E_SCOPE: exact independent review envelope required".into())
    }
    Ok(())
}

fn transfer(length:usize,pages:usize)->Result<(u64,u64)>{
    if !(1..=MAX).contains(&length)||pages!=length.div_ceil(PAGE){
        return Err("E_LIMIT: independent review transfer extent".into())
    }
    // All Java pages (including unused final tail), JNI references, one
    // scratch page and hashing. Native wire + parsed tree charged separately.
    let memory=(pages as u64).checked_mul(PAGE as u64+128).and_then(|n|n.checked_add(PAGE as u64+8192))
        .ok_or("E_LIMIT: review transfer memory")?;
    Ok((memory,(length as u64).div_ceil(8)+pages as u64+1))
}

#[cfg(target_os="android")]
pub(crate) fn verify(id:u64,length:usize,pages:usize,digest:&str,
    mut fill:impl FnMut(usize,&mut[i8])->Result<()>)->Result<EncodedReply>{
    use sha2::{Digest,Sha256};
    let (memory,work)=transfer(length,pages)?;
    if digest.len()!=64||!digest.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){
        return Err("E_TYPE: exact review digest".into())
    }
    let host=get(id)?;
    let mut state=host.state.lock().map_err(|_|"E_INTERNAL: native review lock")?;
    host.cancel.store(false,Ordering::Relaxed);
    let limits=parse_limits(&state)?;
    let HostSession::Native(session)=&state.session else{return Err("E_PERMISSION: native review producer required".into())};
    let revision=session.review_record_revision()?;
    let live=memory.checked_add(length as u64).ok_or("E_LIMIT: review wire")?;
    if live>limits.memory_bytes||work>limits.work{return Err("E_RESOURCE_EXHAUSTED: independent statement transfer".into())}
    let mut bytes=Vec::new();
    {
        let _wire=session.reserve_external(live)?;
        bytes.try_reserve_exact(length)?;
        let mut hash=Sha256::new();
        let mut scratch=[0i8;PAGE];
        for i in 0..pages{
            if host.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: independent review input".into())}
            let start=bytes.len();
            let n=PAGE.min(length-start);
            fill(i,&mut scratch[..n])?;
            bytes.extend(scratch[..n].iter().map(|&v|v as u8));
            hash.update(&bytes[start..]);
        }
        if bytes.len()!=length||format!("{:x}",hash.finalize())!=digest{
            return Err("E_INTEGRITY: independent statement changed during transfer".into())
        }
    }
    // Still under the same host lock. Parser meters structure, then the
    // existing verifier checks BOTH signatures, revocation, exact package,
    // predecessor, frozen policy and every scope/dependency as before.
    request_encoded_locked(&host,&mut state,&bytes,6,memory,work,|raw,q|shape(raw,q,&revision))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn segmented_evidence_cannot_become_general_command_transport(){
        let q=json!({"method":"nativeCompetenceReview","expected":"candidate","maximumReplyBytes":4096,
            "certificate":{"body":{"schema":"asterion.competence-profile/1","contract":{"candidate":"candidate"}}}});
        assert!(shape(b"record",&q,"candidate").is_ok());
        assert!(shape(b"record",&q,"other").is_err());
        for name in ["params","method","target","budget","outputView","diagnosis","sourcePath"]{
            let mut altered=q.clone();altered[name]=json!("nativeTransaction");
            assert!(shape(b"record",&altered,"candidate").is_err());
        }
        let mut diagnostic=json!({"method":"nativeLearningDiagnosisReview","expected":"candidate","maximumReplyBytes":4096,
            "diagnosis":{"body":{"schema":"asterion.learning-diagnosis/1","contract":{"candidate":"candidate"}}}});
        assert!(shape(b"record",&diagnostic,"candidate").is_ok());
        diagnostic["predecessorCertificate"]=q["certificate"].clone();
        assert!(shape(b"record",&diagnostic,"candidate").is_err());
        assert!(transfer(PAGE+1,1).is_err());
        assert!(transfer(0,0).is_err());
        assert!(transfer(MAX+1,MAX/PAGE+1).is_err());
        assert!(transfer(PAGE+1,2).unwrap().0>(PAGE*3)as u64);
    }
}
