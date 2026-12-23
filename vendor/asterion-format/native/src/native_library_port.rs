//! Host-only read capability for embedded Nexus. File mechanisms can invoke
//! the typed boundary, but cannot obtain Android Context, descriptors,
//! arbitrary provider calls, canonical writers or external effects.
use super::*;

pub(crate) type EmbeddedLibrary = Arc<dyn Fn(&str,u32)->Result<String> + Send + Sync>;

impl NativeSession {
    #[cfg(target_os="android")]
    pub(crate) fn review_record_revision(&self)->Result<String>{
        if self.edit||self.output_only||!self.compute||self.source.reader.authority()!=AuthorityState::Authorized||
            self.competence_authorities.is_none()||self.embedded_library.is_none(){
            return Err("E_PERMISSION: read-only embedded producer and independent enrollment required".into())
        }
        Ok(self.source.revision().to_owned())
    }

    pub(crate) fn bind_embedded_library(&mut self, port:EmbeddedLibrary)->Result<()> {
        if self.output_only||!self.compute{
            return Err("E_PERMISSION: embedded Library binding requires a trusted compute session".into());
        }
        if self.task_runtime.as_ref().and_then(|runtime|runtime.get("canonicalAuthority")).is_some_and(|value|!value.is_null()){
            return Err("E_PERMISSION: embedded Library session cannot retain an external canonical writer grant".into());
        }
        if self.embedded_library.is_some(){
            return Err("E_CONFLICT: existing embedded Library binding cannot be retargeted".into());
        }
        self.embedded_library=Some(port);Ok(())
    }
}

// The descriptor adapter enforces the live grant; the native receiver separately
// admits the actual reply's observed identity and byte extent. No full-source
// verification or canonical assertion can be smuggled through a partial read.
fn text_field<'a>(v:&'a Value,key:&str)->Result<&'a str>{
    v[key].as_str().filter(|s|!s.is_empty()&&s.len()<=8192)
        .ok_or_else(||format!("E_SCHEMA: missing bounded Library {key}").into())
}
fn opaque_locator<'a>(v:&'a Value,key:&str)->Result<&'a str>{
    v[key].as_str().filter(|s|!s.is_empty()&&s.len()<=32833)
        .ok_or_else(||format!("E_SCHEMA: bounded Library {key}").into())
}
fn extent(v:&Value,key:&str)->Result<u64>{
    v[key].as_u64().ok_or_else(||format!("E_SCHEMA: invalid Library {key}").into())
}
fn identity(request:&Value,data:&Value,stream:bool)->Result<()>{
    for key in ["assetId","contentPin"] {
        if text_field(request,key)?!=text_field(data,key)? {
            return Err("E_STALE: Library original identity changed".into());
        }
    }
    if stream&&text_field(request,"stream")?!=text_field(data,"stream")?{
        return Err("E_STALE: Library stream token changed".into());
    }
    Ok(())
}
fn sextet(ch:u8)->Option<u8>{
    match ch { b'A'..=b'Z'=>Some(ch-b'A'),b'a'..=b'z'=>Some(ch-b'a'+26),
        b'0'..=b'9'=>Some(ch-b'0'+52),b'+'=>Some(62),b'/'=>Some(63),_=>None }
}
fn canonical_base64(encoded:&str,count:u64,b:&mut Budget<'_>)->Result<()>{
    let n=usize::try_from(count)?;
    let expected=n.checked_add(2).and_then(|v|(v/3).checked_mul(4))
        .ok_or("E_LIMIT: Library encoded byte extent")?;
    let pad=(3-n%3)%3;
    let bytes=encoded.as_bytes();
    if bytes.len()!=expected||expected<pad{
        return Err("E_INTEGRITY: Library encoded byte extent differs from actual range count".into());
    }
    b.charge(encoded.len() as u64,0)?;
    let payload=&bytes[..expected-pad];
    if payload.iter().any(|&v|sextet(v).is_none())||
        bytes[expected-pad..].iter().any(|&v|v!=b'=')||
        (pad!=0&&payload.last().and_then(|&v|sextet(v)).is_none_or(|v|v & (if pad==2{15}else{3}) != 0)){
        return Err("E_INTEGRITY: Library range contains noncanonical base64".into());
    }
    Ok(())
}
fn verify_original_reply(operation:&str,request:&Value,data:&Value,raw_limit:u64,b:&mut Budget<'_>)->Result<()>{
    match operation {
        "originalStreamOpen"=>{
            identity(request,data,false)?;
            text_field(data,"stream")?;
            text_field(data,"mime")?;
            let actual_pin=if data["sourceRevision"].is_null(){text_field(data,"originalSha256")?}
                else{text_field(data,"sourceRevision")?};
            if actual_pin!=text_field(request,"contentPin")?||extent(data,"offset")?!=0||
                extent(data,"maximumBytes")?!=extent(request,"maximumBytes")?||
                data["wholeOriginalVerifiedByRead"]!=false||
                (!data["originalBytes"].is_null()&&data["originalBytes"].as_u64().is_none()){
                return Err("E_INTEGRITY: opened Library stream extent or scope changed".into());
            }
        },
        "originalRange"|"originalStreamNext"=>{
            let stream=operation=="originalStreamNext";
            identity(request,data,stream)?;
            let offset=extent(request,"offset")?;
            let count=extent(data,"bytes")?;
            let end=data["end"].as_bool().ok_or("E_SCHEMA: explicit Library range end")?;
            if extent(data,"offset")?!=offset||count>raw_limit||(!end&&count==0)||
                (!stream&&count<raw_limit&&!end)||data["encoding"]!="base64"||
                data["wholeOriginalVerifiedByRead"]!=false{
                return Err("E_INTEGRITY: Library original range changed extent or verification scope".into());
            }
            let next=offset.checked_add(count).ok_or("E_LIMIT: Library original offset overflow")?;
            if stream&&extent(data,"nextOffset")?!=next{
                return Err("E_INTEGRITY: Library sequential stream advanced by a different extent".into());
            }
            if !stream{text_field(data,"mime")?;}
            canonical_base64(data["data"].as_str().ok_or("E_SCHEMA: Library original encoded bytes")?,count,b)?;
        },
        "originalStreamClose"=>{
            identity(request,data,true)?;
            if data["closed"]!=true{return Err("E_INTEGRITY: Library stream close not observed".into());}
        },
        _=>{},
    }
    Ok(())
}
fn valid_digest(v:&Value)->bool{
    v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))
}
fn retained_filter(request:&Value)->Result<Value>{
    let f=request["filter"].as_object().ok_or("E_SCHEMA: typed retained Library filter")?;
    if f.keys().any(|k|!["name","mimePrefix","collection","minimumBytes","maximumBytes"].contains(&k.as_str())){
        return Err("E_PERMISSION: unsupported retained Library filter".into());
    }
    let mut out=json!({});
    for (key,max) in [("name",256),("mimePrefix",128),("collection",64)]{
        let text=match f.get(key){None=>"",Some(v)=>v.as_str().filter(|s|s.len()<=max&&!s.contains('\0'))
            .ok_or("E_SCHEMA: bounded retained Library filter")?};
        out[key]=json!(text);
    }
    for key in ["minimumBytes","maximumBytes"]{
        out[key]=match f.get(key){None|Some(Value::Null)=>Value::Null,Some(v)=>json!(v.as_u64()
            .filter(|n|*n<=i64::MAX as u64).ok_or("E_SCHEMA: retained Library extent filter")?)};
    }
    if let (Some(min),Some(max))=(out["minimumBytes"].as_u64(),out["maximumBytes"].as_u64()){
        if min>max{return Err("E_SCHEMA: contradictory retained Library extents".into());}
    }
    Ok(out)
}
fn verify_retained_reply(request:&Value,data:&Value)->Result<()>{
    let limit=extent(request,"limit")?;
    if !valid_digest(&data["queryDigest"])||(!request["queryDigest"].is_null()&&request["queryDigest"]!=data["queryDigest"])||
        data["filter"]!=retained_filter(request)?||data["semanticRelevanceComputed"]!=false||
        data["consistency"]!="retained-observed-population"{
        return Err("E_INTEGRITY: retained Library query scope changed".into());
    }
    let sources=extent(data,"sourceCount")?;
    let complete_sources=extent(data,"completeSourceCount")?;
    if sources>256||complete_sources>sources||data["populationComplete"]!=json!(sources==complete_sources){
        return Err("E_INTEGRITY: retained Library coverage changed".into());
    }
    let rows=data["entries"].as_array().ok_or("E_SCHEMA: retained Library candidates")?;
    let complete=data["complete"].as_bool().ok_or("E_SCHEMA: retained Library page termination")?;
    if rows.len() as u64>limit||complete!=data["next"].is_null()||
        (!complete&&(rows.is_empty()||opaque_locator(data,"next")?==request["cursor"].as_str().unwrap_or(""))){
        return Err("E_INTEGRITY: retained Library page did not advance".into());
    }
    let collection=data["filter"]["collection"].as_str().ok_or("E_SCHEMA: retained collection filter")?;
    for row in rows{
        if !valid_digest(&row["contentPin"])||(!row["originalBytes"].is_null()&&row["originalBytes"].as_u64().is_none())||
            (!collection.is_empty()&&text_field(row,"collectionId")?!=collection){
            return Err("E_INTEGRITY: retained candidate changed scope".into());
        }
        text_field(row,"collectionId")?;text_field(row,"assetId")?;text_field(row,"mime")?;opaque_locator(row,"assetToken")?;
    }
    Ok(())
}
pub(super) fn query(port:&EmbeddedLibrary,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let request=&q["library"];
    let operation=operative::field(request,"operation")?;
    let fields:&[&str]=match operation {
        "collections"=>&["operation"],
        "children"=>&["operation","collectionId","folderToken","cursor","limit"],
        "retainedSearch"=>&["operation","filter","queryDigest","cursor","limit"],
        "metadata"=>&["operation","assetToken","assetId","contentPin"],
        "originalRange"=>&["operation","assetToken","assetId","contentPin","offset","length"],
        "originalStreamOpen"=>&["operation","assetToken","assetId","contentPin","maximumBytes"],
        "originalStreamNext"=>&["operation","stream","assetId","contentPin","offset","length"],
        "originalStreamClose"=>&["operation","stream","assetId","contentPin"],
        _=>return Err("E_PERMISSION: only embedded Library read operations are admitted".into()),
    };
    let object=request.as_object().ok_or("E_SCHEMA: typed embedded Library request")?;
    if object.keys().any(|key|!fields.contains(&key.as_str())){
        return Err("E_PERMISSION: unsupported field in embedded Library read".into());
    }
    if operation=="retainedSearch"{
        retained_filter(request)?;
        if !(1..=100).contains(&extent(request,"limit")?)||request["cursor"].is_null()!=request["queryDigest"].is_null(){
            return Err("E_SCHEMA: bounded retained Library continuation".into());
        }
        if !request["cursor"].is_null(){opaque_locator(request,"cursor")?;
            if !valid_digest(&request["queryDigest"]){return Err("E_SCHEMA: retained Library query digest".into());}
        }
    }
    let pinned_metadata=operation=="metadata"&&(object.contains_key("assetId")||object.contains_key("contentPin"));
    if pinned_metadata&&["assetId","contentPin"].iter().any(|key|
        request[*key].as_str().is_none_or(|value|value.is_empty()||value.len()>8192)){
        return Err("E_SCHEMA: pinned Library metadata needs both exact asset identity and content pin".into());
    }
    if matches!(operation,"originalRange"|"originalStreamOpen"|"originalStreamNext"|"originalStreamClose"){
        text_field(request,"assetId")?;text_field(request,"contentPin")?;
        if matches!(operation,"originalStreamNext"|"originalStreamClose"){text_field(request,"stream")?;}
        else{opaque_locator(request,"assetToken")?;}
    }
    if operation=="originalStreamOpen"&&request["maximumBytes"].as_u64().is_none_or(|n|n==0||n>b.limits.read_bytes){
        return Err("E_RESOURCE: finite Library stream extent within the admitted read profile".into());
    }
    let raw_limit=if matches!(operation,"originalRange"|"originalStreamNext"){
        request["length"].as_u64().filter(|n|*n>0&&*n<=32<<10).ok_or("E_RESOURCE: bounded Library original range")?
    }else{0};
    if raw_limit>0 {
        extent(request,"offset")?.checked_add(raw_limit)
            .filter(|n|*n<=i64::MAX as u64).ok_or("E_RESOURCE: Library original range overflow")?;
    }
    let size=crate::native_program::value_bytes(request,b.limits.memory_bytes,0)?;
    if size>65536{return Err("E_RESOURCE_EXHAUSTED: embedded Library request extent".into());}
    let (normalized,encoded_bytes)=crate::native_program::canonical_extent(request,b.limits.memory_bytes,0)?;
    let live_request=size.checked_add(normalized.checked_mul(2).ok_or("E_LIMIT: embedded request projection")?)
        .and_then(|bytes|bytes.checked_add(encoded_bytes)).and_then(|bytes|bytes.checked_add(8192))
        .ok_or("E_LIMIT: embedded request working set")?;
    let reply_memory=b.limits.memory_bytes.checked_sub(live_request).ok_or("E_RESOURCE_EXHAUSTED: embedded request and response overlap")?;
    b.charge(size.checked_mul(8).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: embedded request work")?,0)?;
    let read_remaining=b.limits.read_bytes.saturating_sub(b.read_bytes);
    let response_max=(256u64<<10).min(reply_memory/32).min(b.limits.output_bytes.saturating_sub(b.output_bytes)/2)
        .min(b.limits.work.saturating_sub(b.work)/40).min(read_remaining.saturating_sub(raw_limit));
    if response_max<4096||raw_limit.saturating_mul(2)>response_max/2{
        return Err("E_RESOURCE_EXHAUSTED: embedded Library response workspace".into());
    }
    let encoded=operative::canonical(request)?;
    let encoded_request=std::str::from_utf8(&encoded)?;
    b.charge(0,raw_limit)?;
    let returned=port(encoded_request,u32::try_from(response_max)?)?;
    drop(encoded);
    let transferred=(returned.len()as u64).min(response_max);
    // Binder transfer already happened. Record it before checking cancellation
    // and before any response is promotable; failed parsing cannot refund it.
    b.record_observed(transferred.div_ceil(16)+1,transferred,false)?;
    b.check()?;
    if returned.len() as u64>response_max{return Err("E_RESOURCE_EXHAUSTED: embedded Library reply extent".into());}
    b.with_memory_cap(reply_memory,|b|{
    b.charge(transferred.checked_mul(24).ok_or("E_LIMIT: embedded reply decode work")?,0)?;
    operative::transactions::json_extent(returned.as_bytes(),b)?;
    let mut observed:Value=serde_json::from_str(&returned)?;
    if observed["operation"]!=operation||observed["claimsCanonicalTruth"]!=false||
        observed["authorityWrite"]!=false||!observed["data"].is_object(){
        return Err("E_INTEGRITY: embedded Library observation changed scope".into());
    }
    if pinned_metadata{
        let data=&observed["data"];
        let source_pin=if data["sourceRevision"].is_null(){&data["originalSha256"]}else{&data["sourceRevision"]};
        if data["assetId"]!=request["assetId"]||source_pin!=&request["contentPin"]||
            data["metadataRevision"].as_str().is_none_or(|revision|revision.len()!=64||
                !revision.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f'))){
            return Err("E_STALE: Library metadata is not bound to the exact original and observed metadata revision".into());
        }
    }
    verify_original_reply(operation,request,&observed["data"],raw_limit,b)?;
    if operation=="retainedSearch"{verify_retained_reply(request,&observed["data"])?;}
    if operation=="children" {
        let data=&observed["data"];
        if text_field(data,"collectionId")?!=text_field(request,"collectionId")?||
            data["entries"].as_array().is_none_or(|entries|entries.len() as u64>request["limit"].as_u64().unwrap_or(0))||
            data["complete"].as_bool().is_none(){
            return Err("E_INTEGRITY: Library child page identity or extent changed".into());
        }
    }
    let retained=crate::native_program::value_bytes(&observed,b.limits.memory_bytes,0)?;
    let scratch=b.limits.memory_bytes.checked_sub(retained).and_then(|n|n.checked_sub(transferred))
        .ok_or("E_RESOURCE_EXHAUSTED: encoded Library reply and decoded observation")?;
    drop(returned);
    let digest=b.with_memory_cap(scratch,|b|{
        let (normalized,encoded)=crate::native_program::canonical_extent(&observed,b.limits.memory_bytes,0)?;
        if normalized.checked_mul(2).and_then(|n|n.checked_add(8192)).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: Library observation hash workspace".into());
        }
        b.charge(encoded.checked_mul(2).ok_or("E_LIMIT: embedded observation digest work")?,0)?;
        operative::digest("embedded-nexus-library-observation/v1",&observed)
    })?;
    observed["observationDigest"]=json!(digest);
    b.output(&observed)?;Ok(observed)
    })
}

#[cfg(test)]
mod future_library_port_fixtures{
    use super::*;
    #[test]fn retained_query_requires_exact_continuation_scope_and_coverage(){
        let digest="a".repeat(64);
        let request=json!({"operation":"retainedSearch","filter":{"name":"100%_x","collection":"source"},"cursor":"prior","queryDigest":digest,"limit":1});
        let reply=json!({"queryDigest":digest,"filter":retained_filter(&request).unwrap(),"sourceCount":1,
            "completeSourceCount":0,"populationComplete":false,"entries":[{"collectionId":"source","assetId":"asset",
                "contentPin":"b".repeat(64),"assetToken":"locator","mime":"image/png","originalBytes":12}],
            "next":"next","complete":false,"consistency":"retained-observed-population","semanticRelevanceComputed":false});
        assert!(verify_retained_reply(&request,&reply).is_ok());
        for (field,bad) in [("queryDigest",json!("c".repeat(64))),("populationComplete",json!(true)),
            ("semanticRelevanceComputed",json!(true)),("next",json!("prior")),("entries",json!([]))]{
            let mut changed=reply.clone();changed[field]=bad;
            assert!(verify_retained_reply(&request,&changed).is_err(),"{field}");
        }
        let mut changed=reply;changed["entries"][0]["collectionId"]=json!("another");
        assert!(verify_retained_reply(&request,&changed).is_err());
    }
    #[test]fn cancelled_library_reply_retains_transport_cost_and_no_observation(){
        let cancel=Arc::new(AtomicBool::new(false));let cancelled=cancel.clone();
        let reply=r#"{"operation":"metadata","claimsCanonicalTruth":false,"authorityWrite":false,"data":{"effectiveOwnerRating":0}}"#;
        let port:EmbeddedLibrary=Arc::new(move|_,_|{cancelled.store(true,Ordering::Release);Ok(reply.into())});
        let mut b=Budget::new(Limits::default(),cancel.as_ref());
        let read=json!({"library":{"operation":"metadata","assetToken":"actual-owner-source"}});
        assert!(query(&port,&read,&mut b).is_err());
        assert_eq!(b.read_bytes,reply.len()as u64);
        assert_eq!(b.output_bytes,0);
    }
    #[test]fn a_file_cannot_route_library_mutations_or_change_their_scope(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let port:EmbeddedLibrary=Arc::new(|_,_|Ok(r#"{"operation":"metadata","claimsCanonicalTruth":false,"authorityWrite":false,"data":{"effectiveOwnerRating":0}}"#.into()));
        let read=json!({"library":{"operation":"metadata","assetToken":"actual-owner-source"}});
        assert_eq!(query(&port,&read,&mut b).unwrap()["data"]["effectiveOwnerRating"],0);
        let mut bad=read.clone();bad["library"]["operation"]=json!("canonical");
        assert!(query(&port,&bad,&mut b).is_err());
        let mut bad=read;bad["library"]["uri"]=json!("content://arbitrary");
        assert!(query(&port,&bad,&mut b).is_err());
    }
    #[test]fn exact_source_metadata_preserves_ratings_and_rejects_retargeting(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let port:EmbeddedLibrary=Arc::new(|_,_|Ok(json!({
            "operation":"metadata","claimsCanonicalTruth":false,"authorityWrite":false,
            "data":{"assetId":"asset","sourceRevision":"original-rev","metadataRevision":"a".repeat(64),
                "effectiveOwnerRating":0,"ratings":[{"score":0}],"observations":[{"tag":"observed"}]}
        }).to_string()));
        let mut read=json!({"library":{"operation":"metadata","assetToken":"locator","assetId":"asset","contentPin":"original-rev"}});
        assert_eq!(query(&port,&read,&mut b).unwrap()["data"]["effectiveOwnerRating"],0);
        read["library"]["assetId"]=json!("another-asset");
        assert!(query(&port,&read,&mut b).is_err());
        read["library"].as_object_mut().unwrap().remove("assetId");
        assert!(query(&port,&read,&mut b).is_err());
    }
    #[test]fn original_stream_replies_require_exact_identity_offset_count_and_canonical_encoding(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let request=json!({"assetId":"asset","contentPin":"rev","stream":"stream","offset":13,"length":4});
        let actual=json!({"stream":"stream","assetId":"asset","contentPin":"rev","offset":13,
            "nextOffset":15,"bytes":2,"end":false,"encoding":"base64","data":"AQI=","wholeOriginalVerifiedByRead":false});
        assert!(verify_original_reply("originalStreamNext",&request,&actual,4,&mut b).is_ok());
        for (field,bad) in [("stream",json!("different")),("contentPin",json!("different")),("offset",json!(14)),
            ("nextOffset",json!(16)),("bytes",json!(5)),("data",json!("AQJ=")),("data",json!("A===")),
            ("wholeOriginalVerifiedByRead",json!(true))] {
            let mut changed=actual.clone();changed[field]=bad;
            assert!(verify_original_reply("originalStreamNext",&request,&changed,4,&mut b).is_err(),"{field}");
        }
        let mut eof=actual.clone();eof["bytes"]=json!(0);eof["nextOffset"]=json!(13);eof["data"]=json!("");
        assert!(verify_original_reply("originalStreamNext",&request,&eof,4,&mut b).is_err());
        eof["end"]=json!(true);
        assert!(verify_original_reply("originalStreamNext",&request,&eof,4,&mut b).is_ok());
        assert!(verify_original_reply("originalStreamClose",&request,&json!({"closed":true}),0,&mut b).is_err());
        assert!(verify_original_reply("originalStreamClose",&request,
            &json!({"closed":true,"assetId":"asset","contentPin":"rev","stream":"stream"}),0,&mut b).is_ok());
    }

}
