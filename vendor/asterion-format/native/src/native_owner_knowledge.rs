//! Private, unnumbered personal conclusion authority. Only the exact scoped
//! concluded records (including unknown tombstones and evidence references)
//! enter this package; the observation journal and media remain in Nexus.
//! No permission, owner vote, executable dependency, or K-number is minted.
use crate::{Result,neutral::{ChunkKind,ChunkRead,ChunkWrite,cbor,container::{Reader,Writer,AuthorityState},identity::{AuthorityScope,Digest,NamespaceId,RevisionManifest,SemanticId,TrustedKeys},merkle::MerkleMap},operative::{Budget,Limits},native_session::{native_value,projection}};
use ed25519_dalek::SigningKey;
use serde_json::{json,Value};
use std::{cell::RefCell,collections::BTreeSet,io::Read,path::Path,sync::{Mutex,atomic::AtomicBool}};
const SCHEMA:&str="asterion.owner-conclusions.native/1";
const OBJECT:&str="nexus:owner-preference-conclusion";
const ROLE:&str="objects";
static LOCK:Mutex<()>=Mutex::new(());

fn text<'a>(v:&'a Value,k:&str)->Result<&'a str>{v[k].as_str().filter(|s|!s.is_empty()).ok_or_else(||format!("E_TYPE: personal conclusion {k}").into())}
fn number(v:&Value,k:&str)->Result<u64>{v[k].as_u64().ok_or_else(||format!("E_TYPE: personal conclusion {k}").into())}
fn id(namespace:NamespaceId,q:&Value)->Result<SemanticId>{
    let key=json!([text(q,"domain")?,text(q,"scope")?,text(q,"term")?]);
    // Scoped keys are deterministic and collision-checked against the actual
    // signed record on lookup; no public subject identifier is asserted.
    let mut local:[u8;16]=Digest::domain(b"owner-preference-conclusion/key/1",&serde_json::to_vec(&key)?).0[..16].try_into()?;
    local[6]=(local[6]&15)|0x40;local[8]=(local[8]&63)|0x80;
    let id=SemanticId{namespace,local};id.validate()?;Ok(id)
}
fn selector(q:&Value,revision:u64)->Result<()> {
    if number(q,"dependency")?==0||number(q,"dependency")?>revision{return Err("E_STALE: positive current source dependency".into());}
    let scope:Value=serde_json::from_str(text(q,"scope")?)?;
    if !scope.is_object(){return Err("E_TYPE: explicit personal conclusion scope".into());}
    Ok(())
}
fn validate_row(q:&Value,revision:u64)->Result<()> {
    selector(q,revision)?;
    let issued=number(q,"issuedRevision")?;
    if issued<number(q,"dependency")?||issued>revision{return Err("E_STALE: personal conclusion issue revision".into());}
    if q["conclusion"].is_null(){return Ok(());}
    let row=q["conclusion"].as_object().ok_or("E_TYPE: typed personal conclusion")?;
    // The host may not stash an observation journal, a media payload, or a
    // numeric owner judgement forged from a prediction into this authority.
    let allowed:BTreeSet<_>=["role","key","value","strength","confidence","support","contradiction","specificity","context","evidenceReferences","lastConfirmation","kind","relationships","dependencyRevision","issuedRevision","temporalEvolution","revisedJudgments","provenance","affirmed","state","applicableStatements","contextualExceptions","historicalStatements","historyCount","numericPreference","ownerStatement","ownerStatements","statementEvolution","contextualAlternatives","conflictingStatements","exceptionTo","scopeKind","conflictingScopes"].into_iter().collect();
    if row.keys().any(|k|!allowed.contains(k.as_str())){return Err("E_TYPE: personal conclusion has an unsupported field".into());}
    for key in ["role","key","value","kind"]{text(&q["conclusion"],key)?;}
    if number(&q["conclusion"],"dependencyRevision")?!=number(q,"dependency")?||number(&q["conclusion"],"issuedRevision")?!=issued{return Err("E_STALE: conclusion source fence".into());}
    let references=q["conclusion"]["evidenceReferences"].as_array().ok_or("E_TYPE: exact personal evidence references")?;
    if references.is_empty()||references.iter().any(|r|!r.as_str().is_some_and(|s|!s.is_empty()&&s.len()<=256)){return Err("E_EVIDENCE: personal conclusion lacks exact references".into());}
    Ok(())
}
fn stored(store:&impl ChunkRead,root:MerkleMap,namespace:NamespaceId,selector_value:&Value,revision:u64)->Result<Option<Value>>{
    selector(selector_value,revision)?;
    let id=id(namespace,selector_value)?;
    let Some(digest)=root.get(store,&id.key())? else{return Ok(None)};
    let chunk=store.get(digest)?;
    if chunk.kind!=ChunkKind::OBJECT{return Err("E_TYPE: personal conclusion record kind".into());}
    let record=projection(&cbor::decode_bounded(&chunk.bytes,Default::default(),8<<20)?)?;
    let q=&record["payload"];
    if record["id"]!=id.to_string()||record["kind"]!="Object"||record["type"]!=OBJECT||q["authority"]!=namespace.to_string(){return Err("E_AUTHORITY: wrong personal conclusion record".into());}
    for key in ["domain","scope","term"]{if q[key]!=selector_value[key]{return Err("E_INTEGRITY: personal conclusion scoped key collision".into());}}
    if q["dependency"]!=selector_value["dependency"]||number(q,"issuedRevision")?>revision{return Ok(None)};
    validate_row(q,revision)?;
    Ok(Some(q.clone()))
}
fn manifest(reader:&Reader,namespace:NamespaceId,revision:u64)->Result<RevisionManifest>{
    let m=&reader.manifest().manifest;
    if reader.authority()!=AuthorityState::Authorized||m.namespace!=namespace||m.profile.is_some()||!m.exports.is_empty()||!m.dependencies.is_empty(){return Err("E_AUTHORITY: exact private unnumbered personal Knowledge required".into());}
    let d=projection(&m.discovery)?;
    if d["schema"]!=SCHEMA||d["evidenceAuthority"]!=namespace.to_string()||number(&d,"evidenceRevision")?>revision{return Err("E_STALE: personal Knowledge source authority/revision".into());}
    Ok(m.clone())
}
fn key_file(path:&Path,public:[u8;32])->Result<SigningKey>{
    let mut file=std::fs::File::open(path)?;let mut key=[0u8;32];
    let outcome=(||->Result<SigningKey>{file.read_exact(&mut key)?;let mut extra=[0u8;1];
        let count=file.read(&mut extra);extra.fill(0);if count?!=0{return Err("E_TYPE: exact signing descriptor".into());}
        Ok(SigningKey::from_bytes(&key))})();key.fill(0);let signing=outcome?;
    if signing.verifying_key().to_bytes()!=public{return Err("E_AUTHORITY: personal signing key mismatch".into());}
    Ok(signing)
}
fn lookup(reader:&Reader,m:&RevisionManifest,namespace:NamespaceId,selectors:&[Value],revision:u64,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let root=MerkleMap{root:m.semantic_roots.get(ROLE).copied()};
    let memory=b.limits.memory_bytes.checked_sub(reader.resident_bytes()?).ok_or("E_RESOURCE_EXHAUSTED: personal Knowledge reader")?;
    let cancel=b.cancellation();let budget=RefCell::new(b);let debit=|work,bytes|budget.borrow_mut().charge(work,bytes);
    let store=reader.checked_metered(memory/2,cancel,&debit);
    selectors.iter().map(|q|Ok(stored(&store,root,namespace,q,revision)?.unwrap_or(Value::Null))).collect()
}
/// Host supplies only its private custody path and currently enrolled public
/// key; signing requires the existing unlinked owner descriptor. This API
/// cannot open a producer, train a model or access ordinary source evidence.
pub(crate) fn request(path:&Path,key:Option<&Path>,public:[u8;32],q:&Value,memory:u64)->Result<Value>{
    let _guard=LOCK.lock().map_err(|_|"E_INTERNAL: personal Knowledge lock")?;
    let namespace:NamespaceId=text(q,"authority")?.parse()?;let revision=number(q,"revision")?;
    let operation=text(q,"operation")?;
    if q["schema"]!=SCHEMA||!matches!(operation,"read"|"issue")||!path.is_absolute(){return Err("E_TYPE: private personal Knowledge operation".into());}
    let selectors=q["rows"].as_array().ok_or("E_TYPE: personal conclusion page")?;
    if selectors.len()>100{return Err("E_LIMIT: personal conclusion page") .into();}
    for row in selectors{selector(row,revision)?;}
    let cancel=AtomicBool::new(false);let mut limits=Limits::signed_construction();limits.memory_bytes=limits.memory_bytes.min(memory);
    let mut b=Budget::new(limits,&cancel);let read_limits=crate::native_storage::limits(b.limits.memory_bytes)?;
    let mut trust=TrustedKeys::default();trust.keys.entry(namespace).or_default().insert(public);
    let present=match std::fs::symlink_metadata(path){Ok(m)=>{if !m.file_type().is_file(){return Err("E_PATH: non-regular private Knowledge file".into());}true},Err(e) if e.kind()==std::io::ErrorKind::NotFound=>false,Err(e)=>return Err(e.into())};
    let open=|b:&mut Budget<'_>|crate::native_open::reader(path,read_limits,None,Some(&trust),b);
    let old=if present{Some(open(&mut b)?)}else{None};
    if operation=="read"{
        let Some(old)=old else{return Ok(json!({"schema":SCHEMA,"authority":namespace.to_string(),"revision":revision,"nativeRevision":null,"rows":vec![Value::Null;selectors.len()]}))};
        let m=manifest(&old,namespace,revision)?;let rows=lookup(&old,&m,namespace,selectors,revision,&mut b)?;
        return Ok(json!({"schema":SCHEMA,"authority":namespace.to_string(),"revision":revision,"nativeRevision":old.revision().to_string(),"rows":rows}));
    }
    let signer=key_file(key.ok_or("E_PERMISSION: personal Knowledge signing descriptor required")?,public)?;
    let mut seen=BTreeSet::new();for row in selectors{validate_row(row,revision)?;if !seen.insert(id(namespace,row)?){return Err("E_CONFLICT: duplicate scoped personal conclusion".into());}}
    let (parent,mut m,unchanged)=if let Some(old)=old{
        let m=manifest(&old,namespace,revision)?;let values=lookup(&old,&m,namespace,selectors,revision,&mut b)?;
        let unchanged=values.iter().zip(selectors).map(|(old,row)|!old.is_null()&&["domain","scope","term","dependency","issuedRevision","conclusion"].into_iter().all(|k|old[k]==row[k])).collect::<Vec<_>>();
        if unchanged.iter().all(|v|*v){return Ok(json!({"schema":SCHEMA,"authority":namespace.to_string(),"revision":revision,"nativeRevision":old.revision().to_string(),"rows":values}));}
        (Some(old.revision()),Some(m),unchanged)
    }else{(None,None,vec![false;selectors.len()])};
    // App evidence revision is fenced until this call returns. Container CAS
    // additionally prevents a second writer from changing its logical head.
    let temporary=if parent.is_none(){Some(tempfile::Builder::new().prefix("owner-knowledge-pending-").tempfile_in(path.parent().ok_or("E_PATH: private owner directory")?)?.into_temp_path())}else{None};
    let mut writer=if let Some(parent)=parent{crate::native_open::append(path,read_limits,parent,None,&trust,&mut b)?}else{
        let tmp=temporary.as_ref().unwrap();std::fs::remove_file(tmp)?;Writer::create(tmp,read_limits)?
    };
    if m.is_none(){let genesis=crate::native_storage::genesis(namespace,"Nexus private personal preference conclusions",&signer,&mut b)?;
        let root=crate::native_storage::put(&mut writer,ChunkKind::AUTHORITY,&genesis,&mut b)?;m=Some(RevisionManifest::new(namespace,root,None)?);}
    let mut m=m.unwrap();let mut root=MerkleMap{root:m.semantic_roots.get(ROLE).copied()};
    {
        let mut store=crate::native_storage::Store{writer:&mut writer,budget:RefCell::new(&mut b)};
        for (row,unchanged) in selectors.iter().zip(unchanged){if unchanged{continue;}
            let id=id(namespace,row)?;let mut payload=row.clone();payload["authority"]=json!(namespace.to_string());
            // Fixed wire payload, scoped conclusion only. Unknown remains a
            // durable tombstone; it is not the numeric personal rating zero.
            let record=json!({"id":id.to_string(),"kind":"Object","type":OBJECT,"payload":payload});
            let bytes=cbor::encode(&native_value(&record)?,Default::default())?;
            let digest=store.put(ChunkKind::OBJECT,&bytes)?;root=root.insert(&mut store,&id.key(),digest)?;
        }
    }
    if let Some(root)=root.root{m.semantic_roots.insert(ROLE.into(),root);}
    m.parents=parent.into_iter().collect();m.discovery=native_value(&json!({"schema":SCHEMA,"evidenceAuthority":namespace.to_string(),"evidenceRevision":revision,"ownerReferenceOnly":true}))?;
    let signed=crate::native_storage::sign(m,AuthorityScope::publication(namespace,0),&signer,&mut b)?;
    crate::native_storage::commit(&mut writer,signed,&trust,&mut b,memory,u64::MAX)?;drop(writer);
    if let Some(tmp)=temporary{std::fs::hard_link(&tmp,path)?;crate::operative::durable::sync_directory(path.parent().unwrap())?;}
    let reader=open(&mut b)?;let m=manifest(&reader,namespace,revision)?;let rows=lookup(&reader,&m,namespace,selectors,revision,&mut b)?;
    if rows.iter().any(Value::is_null){return Err("E_INTEGRITY: issued scoped conclusion failed native readback".into());}
    Ok(json!({"schema":SCHEMA,"authority":namespace.to_string(),"revision":revision,"nativeRevision":reader.revision().to_string(),"rows":rows}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn page(ns:NamespaceId,rev:u64,operation:&str,rows:Vec<Value>)->Value{json!({"schema":SCHEMA,"authority":ns.to_string(),"revision":rev,"operation":operation,"rows":rows})}
    fn conclusion(dep:u64,affirmed:bool)->Value{json!({"domain":"values","scope":"{}","term":"[\"principle\",\"depth\",\"reasoning\"]","dependency":dep,"issuedRevision":dep,
      "conclusion":{"role":"principle","key":"depth","value":"reasoning","kind":"owner-proposition","affirmed":affirmed,"strength":null,"confidence":null,
      "context":{},"evidenceReferences":[format!("direct-{dep}")],"dependencyRevision":dep,"issuedRevision":dep}})}
    #[test]
    fn durable_scoped_native_conclusion_is_unnumbered_and_replays_correction_not_old_value()->Result<()>{
        let dir=tempfile::tempdir()?;let file=dir.path().join("owner.asterion");let seed=dir.path().join("key");let raw=[23u8;32];
        std::fs::write(&seed,raw)?;let public=SigningKey::from_bytes(&raw).verifying_key().to_bytes();let owner=NamespaceId::mint()?;
        let initial=conclusion(1,true);let memory=256<<20;
        let first=request(&file,Some(&seed),public,&page(owner,1,"issue",vec![initial.clone()]),memory)?;
        let exact=first["nativeRevision"].clone();assert!(file.is_file());
        let reopen=request(&file,None,public,&page(owner,1,"read",vec![initial.clone()]),memory)?;
        assert_eq!(reopen["nativeRevision"],exact);assert_eq!(reopen["rows"][0]["conclusion"]["affirmed"],true);
        assert!(reopen["rows"][0]["conclusion"]["strength"].is_null());
        let bytes=file.metadata()?.len();let repeated=request(&file,Some(&seed),public,&page(owner,1,"issue",vec![initial]),memory)?;
        assert_eq!(repeated["nativeRevision"],exact);assert_eq!(file.metadata()?.len(),bytes);
        let corrected=conclusion(2,false);
        let stale=request(&file,None,public,&page(owner,2,"read",vec![corrected.clone()]),memory)?;assert!(stale["rows"][0].is_null());
        let next=request(&file,Some(&seed),public,&page(owner,2,"issue",vec![corrected.clone()]),memory)?;
        assert_ne!(next["nativeRevision"],exact);assert_eq!(next["rows"][0]["conclusion"]["affirmed"],false);
        let previous=conclusion(1,true);let stale=request(&file,None,public,&page(owner,2,"read",vec![previous]),memory)?;assert!(stale["rows"][0].is_null());
        let mut trust=TrustedKeys::default();trust.keys.entry(owner).or_default().insert(public);let r=Reader::open(&file,Default::default(),|m|trust.authorize(m))?;
        assert_eq!(r.manifest().manifest.profile,None);assert_eq!(r.manifest().manifest.parents,vec![exact.as_str().unwrap().parse()?]);
        let mut withdrawn=conclusion(3,false);withdrawn["conclusion"]=Value::Null;
        let last=request(&file,Some(&seed),public,&page(owner,3,"issue",vec![withdrawn]),memory)?;
        assert!(last["rows"][0].is_object()&&last["rows"][0]["conclusion"].is_null());
        assert!(request(&file,None,public,&page(NamespaceId::mint()?,3,"read",vec![corrected.clone()]),memory).is_err());
        assert!(request(&file,None,public,&page(owner,2,"read",vec![corrected]),memory).is_err());
        Ok(())
    }
}
