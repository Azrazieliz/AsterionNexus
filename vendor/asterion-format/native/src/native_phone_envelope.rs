//! A privately selected immutable case set, not a new authorization type.
//! The app verifies the signed pointer before every resume. The native
//! authority rebinds exactly the original body before opening ANY ledger,
//! key or producer, even on withdrawal, status and retired-evidence replay.
//! No imported mechanism, training request or general evolution operation
//! can supply a reference here. Inline phoneReview remains wire-compatible.
use super::*;

const TRANSIENT:[&str;4]=["signingKeyFile","reviewControl","historicalReplay","productionReplay"];
const SCHEMA:&str="nexus.phone-evidence/1";

fn fingerprint<'a>(q:&'a Value,key:&str)->Result<&'a str>{
    let text=q[key].as_str().ok_or("E_TYPE: private evidence identity")?;
    if text.len()!=64||!text.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){
        return Err("E_TYPE: private evidence digest".into())
    }
    Ok(text)
}

pub(super) fn reopen(q:&Value,cancel:&AtomicBool,b:&mut Budget<'_>)->Result<Value>{
    let page=&q["sealedRequest"];
    if page["schema"]!=SCHEMA||page.as_object().is_none_or(|v|v.len()!=6)||
        q.as_object().is_none_or(|v|v.keys().any(|k|!TRANSIENT.contains(&k.as_str())&&
            !matches!(k.as_str(),"operation"|"budget"|"ledger"|"sealedRequest")))||
        q["operation"]!="phoneReview"||q["signingKeyFile"].as_str().is_none()||
        TRANSIENT[1..].iter().filter(|key|q.get(**key).is_some()).count()>1{
        return Err("E_PERMISSION: detached review accepts exactly one private control".into())
    }
    let generation=fingerprint(page,"generation")?;
    let candidate=fingerprint(page,"candidate")?;
    let digest=fingerprint(page,"sha256")?;
    let extent=page["bytes"].as_u64().ok_or("E_TYPE: private evidence extent")?;
    if extent==0||extent>64<<20||extent>b.limits.memory_bytes/8||
        page["workingBytes"]!=q["budget"]["memory_bytes"]||!page["workingBytes"].is_u64(){
        return Err("E_RESOURCE_EXHAUSTED: private evaluator input under current lease".into())
    }
    let ledger=Path::new(operative::field(q,"ledger")?);
    let root=ledger.parent().ok_or("E_PATH: private evaluator scope")?;
    if ledger.file_name()!=Some(std::ffi::OsStr::new("ledger"))||
        root.file_name()!=Some(std::ffi::OsStr::new("independent-review"))||root.canonicalize()?.as_path()!=root{
        return Err("E_PATH: independent review storage".into())
    }
    let path=root.join(format!("{candidate}-{generation}.evidence"));
    b.check()?;
    if !std::fs::symlink_metadata(&path)?.is_file(){return Err("E_PATH: evidence must be a private regular file".into())}
    let mut options=OpenOptions::new();
    options.read(true);
    #[cfg(target_os = "android")]{
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK);
    }
    let mut f=options.open(&path)?;
    let info=f.metadata()?;
    if !info.is_file()||info.len()!=extent{return Err("E_INTEGRITY: private evidence size changed".into())}
    let n=usize::try_from(extent)?;
    let mut bytes=Vec::new();
    bytes.try_reserve_exact(n)?;
    let mut hash=Sha256::new();
    while bytes.len()<n{
        let start=bytes.len();
        let width=(n-start).min(65536);
        b.charge(u64::try_from(width)?.checked_mul(8).ok_or("E_LIMIT: evidence work")?,u64::try_from(width)?)?;
        bytes.resize(start+width,0);
        f.read_exact(&mut bytes[start..])?;
        hash.update(&bytes[start..]);
    }
    if f.metadata()?.len()!=extent||format!("{:x}",hash.finalize())!=digest{
        return Err("E_INTEGRITY: independent review authorization changed".into())
    }
    let mut parser=b.limits.clone();
    parser.work=parser.work.checked_sub(b.work).ok_or("E_LIMIT: independent parser work")?;
    let (mut body,work)=crate::host::parse_json_metered(&bytes,parser,cancel)?;
    b.charge(work,0)?;
    drop(bytes);
    if body["generation"]!=generation||body["target"]["candidateSha256"]!=candidate||
        body["operation"]!=q["operation"]||body["ledger"]!=q["ledger"]||body["budget"]!=q["budget"]||
        body["executionAuthorized"]!=true||body["evaluationGrant"]!=true||body["independentCustody"]!=true||
        body.get("sealedRequest").is_some()||TRANSIENT.iter().any(|key|body.get(*key).is_some()){
        return Err("E_BINDING: independent evidence and step authority differ".into())
    }
    // The only in-memory overlay is the existing host-only signer and at
    // most one existing action. No request field can override the evidence.
    let extent=crate::native_program::value_bytes(&body,b.limits.memory_bytes,0)?;
    let step=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
    if extent.checked_add(step).is_none_or(|total|total>b.limits.memory_bytes/2){
        return Err("E_RESOURCE_EXHAUSTED: detached observation request".into())
    }
    for key in TRANSIENT{if let Some(value)=q.get(key){body[key]=value.clone();}}
    b.check()?;
    Ok(body)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn restored_controls_cannot_substitute_evidence_or_authority()->Result<()>{
        let dir=tempfile::tempdir()?;
        let root=dir.path().canonicalize()?.join("independent-review");
        std::fs::create_dir(&root)?;
        let (candidate,generation)=("a".repeat(64),"b".repeat(64));
        let ledger=root.join("ledger");
        let budget=json!({"memory_bytes":8388608u64});
        let request=json!({"operation":"phoneReview","ledger":ledger,"target":{"candidateSha256":candidate},
            "budget":budget,"generation":generation,"independentCustody":true,"executionAuthorized":true,
            "evaluationGrant":true,"cases":[{"family":"first"}]});
        let data=serde_json::to_vec(&request)?;
        let path=root.join(format!("{candidate}-{generation}.evidence"));
        std::fs::write(&path,&data)?;
        let pointer=json!({"schema":SCHEMA,"generation":generation,"candidate":candidate,
            "sha256":format!("{:x}",Sha256::digest(&data)),"bytes":data.len(),"workingBytes":8388608u64});
        let step=json!({"operation":"phoneReview","budget":budget,"ledger":ledger,
            "signingKeyFile":"private","sealedRequest":pointer,"reviewControl":"reserve"});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let restored=reopen(&step,&cancel,&mut b)?;
        assert_eq!(restored["cases"],request["cases"]);
        assert_eq!(restored["reviewControl"],"reserve");
        assert!(restored.get("sealedRequest").is_none());
        assert_eq!(b.read_bytes,data.len() as u64);
        assert!(!ledger.exists());
        let mut changed=step.clone();
        changed["cases"]=json!([]);
        assert!(reopen(&changed,&cancel,&mut b).is_err());
        let mut changed=step.clone();
        changed["productionReplay"]=json!({});
        assert!(reopen(&changed,&cancel,&mut b).is_err());
        let mut changed=step.clone();
        changed["budget"]["work"]=json!(1);
        assert!(reopen(&changed,&cancel,&mut b).is_err());
        let mut wrong=data;
        wrong[0]=b'[';
        std::fs::write(&path,&wrong)?;
        assert!(reopen(&step,&cancel,&mut b).is_err());
        assert!(!ledger.exists());
        Ok(())
    }
}
