//! Durable, exact original capture for the existing authenticated Nexus corpus.
//! Only the phone host supplies a live descriptor and receipt. The E09 journal
//! owns the immutable source pin and native identities before the effect.
use super::*;

fn grant(c:&Value)->Result<&Value>{
    let g=c.get("nexusOriginalCapture").filter(|v|v.is_object()).ok_or("E_PERMISSION: opening Nexus research capture grant")?;
    label(g,"providerPackage",512)?;decode_hex::<32>(&label(g,"providerSigner",64)?)?;
    positive(g,"maximumCacheBytes",1<<36)?;positive(g,"maximumReadWork",u64::MAX)?;
    let chunk=positive(g,"chunkBytes",1<<20)?;if chunk<4096{return Err("E_RESOURCE: native research capture chunk layout".into());}
    positive(g,"maximumTextWindowScalars",65536)?;
    let snapshots=array(g,"snapshots",4096)?;
    if snapshots.is_empty(){return Err("E_PERMISSION: exact owner-granted research snapshots required".into());}
    for snapshot in snapshots{
        for field in ["id","revision","taxonomyRevision","queryDigest"]{label(snapshot,field,8192)?;}
    }
    Ok(g)
}
fn web_pin(pin:&Value)->bool{pin["contract"]=="asterion.web-original/1"}
fn web_provider<'a>(c:&'a Value,pin:&Value)->Result<&'a Value>{
    let grant=c.get("webOriginalCapture").filter(|v|v.is_object()).ok_or("E_PERMISSION: explicit authorized web research grant")?;
    let provider=array(grant,"providers",64)?.iter().find(|p|p["id"]==pin["providerId"]&&p["api"]==pin["api"])
        .ok_or("E_PERMISSION: exact approved web endpoint required")?;
    if provider["researchAuthorized"]!=true||label(provider,"researchRightsReference",4096)?.is_empty()||
        !operative::field(provider,"api")?.starts_with("https://"){return Err("E_PERMISSION: actual owner-selected HTTPS research source and rights required".into());}
    let now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_millis();
    if positive(provider,"expiresAtEpochMs",u64::MAX)? as u128<=now{return Err("E_REVOKED: current authorized HTTPS provider grant expired".into());}
    match provider["kind"].as_str(){
        Some("pinned-https")=>{
            if pin["sourceKind"]!="HTTPS-PINNED"||!array(provider,"documents",4096)?.iter().any(|document|document==pin){
                return Err("E_PERMISSION: exact pinned HTTPS document must remain in the current owner grant".into());
            }
        }
        None|Some("mediawiki")=>{
            if pin["sourceKind"]!="HTTPS-MEDIAWIKI"{return Err("E_PERMISSION: MediaWiki source contract differs".into());}
        }
        _=>return Err("E_TYPE: unsupported authorized web provider kind".into())
    }
    Ok(provider)
}
fn capture_grant<'a>(c:&'a Value,pin:&Value)->Result<&'a Value>{
    if !web_pin(pin){return grant(c);}
    web_provider(c,pin)?;
    let g=&c["webOriginalCapture"];
    positive(g,"maximumCacheBytes",1<<36)?;positive(g,"maximumReadWork",u64::MAX)?;
    if positive(g,"chunkBytes",1<<20)?<4096{return Err("E_RESOURCE: native research capture chunk layout".into());}
    positive(g,"maximumTextWindowScalars",65536)?;Ok(g)
}
fn discovery_pin(receipt:&Value)->Result<Value>{
    if !web_pin(receipt){return crate::native_session::input::immutable_nexus_receipt(receipt);}
    let mut pin=crate::native_session::input::immutable_web_receipt(receipt)?;
    pin.as_object_mut().ok_or("E_TYPE: exact web pin")?.remove("originalSha256");Ok(pin)
}
fn construction_allowed(c:&Value,pin:&Value)->bool{
    if web_pin(pin){return web_provider(c,pin).is_ok_and(|p|p["constructionAuthorized"]==true&&p["constructionRightsReference"].as_str().is_some_and(|v|!v.is_empty()));}
    c["nexusOriginalCapture"]["snapshots"].as_array().is_some_and(|rows|rows.iter().any(|row|
        row["id"]==pin["snapshotId"]&&row["revision"]==pin["snapshotRevision"]&&row["taxonomyRevision"]==pin["taxonomyRevision"]&&row["constructionAuthorized"]==true))
}
fn post_submission(s:&Value)->bool{matches!(s["phase"].as_str(),Some("submitted"|"approved"|"admitting"|"admitted"))}
fn approved_original(s:&Value,plan:&Value)->bool{
    let source=&plan["source"];let receipt=&plan["acceptedReceipt"];let media=&plan["action"]["media"];
    let Some(hash)=source["sha256"].as_str()else{return false;};
    if !post_submission(s)||receipt.as_str().is_none(){return false;}
    let owner=&s["submission"]["body"];
    if owner["ownerAuthorized"]!=true||owner["run"]!=s["id"]||owner["producer"]!=s["owner"]||
        owner["revision"]!=s["baseline"]||owner["scope"]!=s["scope"]{
        return false;
    }
    let queue=&s["admission"]["constructionQueue"]["body"];
    if queue.is_object(){
        let Some(binding)=queue["sourceBindings"].get(hash).filter(|binding|binding.is_object())else{return false;};
        return binding["researchReceipt"]==*receipt&&binding["modality"]==*media&&
            ["sha256","bytes","mime","groups"].iter().all(|field|binding[*field]==source[*field])&&
            same_resource(binding,&source["resource"]);
    }
    let Some(decisions)=owner["decisions"].as_array()else{return false;};
    if media=="image"{
        return decisions.iter().any(|row|{
            let choice=&row["identityChoice"];
            row["decision"]=="include"&&std::iter::once(&choice["portraitReview"])
                .chain(choice["supportingPortraitReviews"].as_array().into_iter().flatten()).any(|portrait|
                    portrait["state"]=="native-identity-verified"&&portrait["sha256"]==hash&&portrait["receipt"]==*receipt&&
                    same_resource(&portrait["ownerInspection"]["resource"],&source["resource"]))
        });
    }
    if media!="text"{return false;}
    // Text assertions identify immutable contents, not a particular
    // occurrence. An ambiguous same-byte original is not authorized by
    // hash alone; this matches the eventual signed queue's unique binding.
    let mut originals=s["acquired"].as_array().into_iter().flatten().filter(|row|row["source"]["sha256"]==hash);
    if originals.next().is_none_or(|row|row["receipt"]!=*receipt||row["media"]!="text")||originals.next().is_some(){return false;}
    decisions.iter().any(|row|row["decision"]=="include"&&row["candidate"]["evidence"].as_array().is_some_and(|claims|
        claims.iter().any(|claim|claim["sourceSha256"]==hash&&claim["contested"]!=true)))
}
fn construction_authorized(c:&Value,s:&Value,plan:&Value)->bool{
    // Discovering and retaining research evidence is not permission to
    // retrieve it for K01 construction. The host's separate capability
    // only becomes actionable for the existing exact owner-reviewed source.
    approved_original(s,plan)&&construction_allowed(c,&plan["pin"])
}
fn restoring(s:&Value,plan:&Value)->bool{
    !plan["acceptedReceipt"].is_null()&&(matches!(s["phase"].as_str(),Some("investigating"|"review"|"awaiting-host"))||
        approved_original(s,plan))
}
fn groups(pin:&Value)->Result<BTreeSet<String>>{
    fn lineage(v:&Value)->Result<String>{
        v.as_str().filter(|v|!v.trim().is_empty()&&v.len()<=4096&&!v.chars().any(char::is_control))
            .map(str::to_owned).ok_or_else(||"E_EVIDENCE: exact original work lineage".into())
    }
    let mut result=BTreeSet::new();
    if pin["contract"]=="asterion.nexus-corpus/1"{
        // Collection/location records are provenance, not work lineage.
        // Preserve them unchanged in the original pin. Only independently
        // asserted sourceWork and groups are used as independent-source keys.
        if let Some(work)=pin.get("provenance").and_then(|v|v.get("sourceWork")).filter(|v|!v.is_null()){
            result.insert(lineage(work)?);
        }
        if !pin["groups"].is_null(){
            for group in array(pin,"groups",4096)?{result.insert(lineage(group)?);}
        }
        let mut legacy=BTreeSet::new();
        if !pin["sourceGroups"].is_null(){
            for group in array(pin,"sourceGroups",4096)?{
                if group.is_object(){
                    for key in ["collectionId","kind","sourceIdentity"]{label(group,key,8192)?;}
                }else{legacy.insert(lineage(group)?);}
            }
        }
        // Earlier external corpus v1 adapters used actual string work
        // groups in sourceGroups. Do not equate any structured source ID
        // with that historical representation.
        if result.is_empty(){result=legacy;}
    }else{
        for field in ["sourceGroups","groups"]{
            if pin[field].is_null(){continue;}
            for group in array(pin,field,4096)?{result.insert(lineage(group)?);}
        }
    }
    if result.is_empty(){return Err("E_EVIDENCE: original work lineage required".into());}Ok(result)
}
fn check_pin(c:&Value,action:&Value,hit:&Value,pin:&Value)->Result<()>{
    if web_pin(pin){
        let provider=web_provider(c,pin)?;capture_grant(c,pin)?;
        if !matches!(pin["sourceKind"].as_str(),Some("HTTPS-MEDIAWIKI"|"HTTPS-PINNED"))||pin["claimsCanonicalTruth"]!=false||pin["locator"]!=hit["locator"]||pin.get("originalSha256").is_some(){
            return Err("E_AUTHORITY: exact web discovery identity must precede selected-byte capture".into());
        }
        for field in ["assetId","assetRevision","locator"]{label(pin,field,8192)?;}
        let direct=pin["sourceKind"]=="HTTPS-PINNED";
        let sha=if direct{let sha=label(pin,"remoteSha256",64)?;decode_hex::<32>(&sha)?;sha}else{let sha=label(pin,"remoteSha1",40)?;decode_hex::<20>(&sha)?;sha};
        let mut complete=pin.clone();complete["originalSha256"]=json!("0".repeat(64));
        if discovery_pin(&complete)?!=*pin{return Err("E_INTEGRITY: exact immutable web source projection".into());}
        let locator=operative::field(pin,"locator")?;
        if !locator.starts_with("https://"){return Err("E_PERMISSION: only actual HTTPS original locators".into());}
        if !direct&&action["media"]=="image"&&!provider["imageOrigins"].as_array().is_some_and(|a|a.iter().any(|v|v.as_str().is_some_and(|origin|locator.strip_prefix(origin).is_some_and(|tail|tail.starts_with('/'))))){
            return Err("E_PERMISSION: image is outside owner-approved HTTPS original origins".into());
        }
        if !direct&&action["media"]=="text"&&!locator.starts_with(format!("{}?",operative::field(provider,"api")?).as_str()){return Err("E_PERMISSION: text revision locator is outside exact authorized API".into());}
        positive(pin,"originalBytes",positive(c,"maximumOriginalBytes",1<<34)?)?;
        let group=label(hit,"sourceGroup",512)?;
        let approved=label(provider,"lineageGroup",512)?;
        let lineage=groups(pin)?;
        let content_group=if direct{format!("content-sha256:{sha}")}else{format!("content-sha1:{sha}")};
        if group!=approved||!lineage.contains(&approved)||!lineage.contains(&content_group){
            return Err("E_EVIDENCE: exact approved web lineage and remote original hash required".into());
        }
        let mime=label(pin,"mime",256)?;
        if (action["media"]=="image"&&!mime.starts_with("image/"))||(action["media"]=="text"&&!crate::native_session::input::research_text_mime(&mime)){return Err("E_TYPE: actual web research modality".into());}
        if !direct&&action["media"]=="text"&&mime!="text/plain"{return Err("E_TYPE: MediaWiki main revision text stream".into());}
        return Ok(());
    }
    let g=grant(c)?;
    if pin["contract"]!="asterion.nexus-corpus/1"||pin["sourceKind"]!="NEXUS"||pin["claimsCanonicalTruth"]!=false||
        pin["providerPackage"]!=g["providerPackage"]||pin["providerSigner"]!=g["providerSigner"]||
        crate::native_session::input::immutable_nexus_receipt(pin)?!=*pin{
        return Err("E_AUTHORITY: discovery did not retain the exact approved Nexus provider original pin".into());
    }
    if !array(g,"snapshots",4096)?.iter().any(|snapshot|snapshot["id"]==pin["snapshotId"]&&
        snapshot["revision"]==pin["snapshotRevision"]&&snapshot["taxonomyRevision"]==pin["taxonomyRevision"]){
        return Err("E_AUTHORITY: original is outside the exact opening research snapshot grant".into());
    }
    for field in ["assetId","assetRevision","metadataRevision","snapshotId","snapshotRevision","taxonomyRevision"]{label(pin,field,8192)?;}
    super::pin(pin,"originalSha256")?;positive(pin,"originalBytes",positive(c,"maximumOriginalBytes",1<<34)?)?;
    let group=label(hit,"sourceGroup",512)?;
    if !groups(pin)?.contains(&group){return Err("E_EVIDENCE: selected hit and original work lineage differ".into());}
    let mime=label(pin,"mime",256)?;
    if (action["media"]=="image"&&!mime.starts_with("image/"))||(action["media"]=="text"&&!crate::native_session::input::research_text_mime(&mime)){
        return Err("E_TYPE: actual original does not match the admitted native research modality".into());
    }
    Ok(())
}
// A separately attributed Character can use the same captured image. Reuse
// only its exact accepted occurrence, never an identity, observation, mask,
// approval or score associated with the other candidate.
fn reusable_image<'a>(s:&'a Value,candidate:&Value,hit:&Value,now:u64,b:&mut Budget<'_>)->Result<Option<&'a Value>>{
    if !hit["originalPin"].is_object()||candidate["portraitAttributionConflicts"].as_array().is_none_or(|v|!v.is_empty()){
        return Ok(None);
    }
    let references=array(candidate,"portraitAttributions",32768)?;
    let mut found=None;
    for row in array(s,"acquired",4096)?{
        b.branch()?;
        let source=&row["source"];
        if row["media"]!="image"||row["locator"]!=hit["locator"]||source["sourceGroup"]!=hit["sourceGroup"]||
            source["provenance"]!=hit["originalPin"]||source["notBefore"].as_u64().is_none_or(|n|n>now)||
            source["expires"].as_u64().is_none_or(|n|n<=now)||
            source["purposes"].as_array().is_none_or(|p|!p.iter().any(|v|v=="research")){continue;}
        if found.is_some(){return Ok(None);}
        found=Some(row);
    }
    let Some(row)=found else{return Ok(None);};
    let hash=pin(&row["source"],"sha256")?;
    for prior in array(candidate,"portraits",4096)?{
        b.branch()?;
        if prior["receipt"]==row["receipt"]{return Ok(None);}
    }
    for claim in references{
        b.branch()?;
        if claim["role"]=="portraitAttribution"&&claim["contested"]==false&&claim["lineage"]["status"]=="pinned"&&
            matches!(claim["identityBinding"].as_str(),Some("pinned-correspondence"|"exact-original-mention"))&&
            (claim["exactReference"]==row["locator"]||claim["exactReference"]==hash){
            return Ok(Some(row));
        }
    }
    Ok(None)
}
pub(super) fn reuse_research_image(c:&Value,s:&mut Value,action:&Value,now:u64,b:&mut Budget<'_>)->Result<bool>{
    if action["kind"]!="acquire"||action["media"]!="image"||!action["candidateKey"].is_string()||
        s["sourceRecovery"].as_array().is_none_or(|rows|!rows.is_empty()){return Ok(false);}
    let Some(key)=portrait_transport_candidate(s,action,b)? else{return Ok(false);};
    let candidate=array(&s["proposal"],"candidates",4096)?.iter().find(|row|row["key"]==key)
        .ok_or("E_INTEGRITY: retained image candidate disappeared")?;
    let hit=selected_discovery(s,action)?;
    let Some(row)=reusable_image(s,candidate,hit,now,b)? else{return Ok(false);};
    let receipt=pin(row,"receipt")?;
    let capture=&s["transportReceipts"][&receipt]["body"];
    let Some(plan)=capture["requestDigest"].as_str().and_then(|id|s["capturePlans"].get(id))else{return Ok(false);};
    if capture["status"]!="ok"||plan["acceptedReceipt"]!=receipt||plan["source"]!=row["source"]||plan["pin"]!=hit["originalPin"]{
        return Err("E_INTEGRITY: retained research image differs from the accepted capture".into());
    }
    check_pin(c,action,hit,&plan["pin"])?;
    b.charge(crate::native_program::value_bytes(&row["source"],b.limits.memory_bytes,0)?,0)?;
    let item=json!({"source":row["source"],"receipt":receipt,"identityVerified":false});
    let list=object(s,"portraits")?.entry(key).or_insert_with(||json!([]));
    list.as_array_mut().ok_or("E_INTEGRITY: portrait reference frontier")?.push(item);
    append(s,"history",json!({"kind":"reuse-image","goal":action["goal"],"locator":action["locator"],
        "hit":action["hit"],"discoveryPin":action["discoveryPin"],"originalReceipt":receipt}))?;
    Ok(true)
}
fn exact_handle(value:&Value)->Value{
    let mut handle=serde_json::Map::new();
    for key in ["namespace","revision","object","lease","lease_epoch","generation","selector"]{handle.insert(key.into(),value[key].clone());}
    Value::Object(handle)
}
fn same_resource(a:&Value,b:&Value)->bool{
    a.is_object()&&b.is_object()&&["namespace","revision","object"].iter().all(|key|a[*key]==b[*key]&&!a[*key].is_null())
}
fn capture_reader<'a>(c:&'a Value,plan:&Value)->Option<&'a Value>{
    match plan["action"]["media"].as_str(){
        Some("text")=>c.get("linguisticProvider"),Some("image")=>c.get("portraitProvider"),_=>None,
    }.filter(|v|!v.is_null())
}
pub(super) fn reader_resource(source:&Value)->Result<&Value>{
    let owner=&source["resource"];
    let Some(reader)=source.get("readerResource")else{return Ok(owner);};
    if !same_resource(owner,reader)||reader["generation"]!=owner["generation"]||
        reader["lease_epoch"]!=owner["lease_epoch"]||reader["selector"]!=""||owner["selector"]!=""||
        reader["lease"]==owner["lease"]||reader["lease"].as_str().is_none_or(str::is_empty){
        return Err("E_INTEGRITY: reader cannot substitute the signed original occurrence".into());
    }
    Ok(reader)
}
fn recovery_projection(key:&str,plan:&Value,keys_only:bool)->Value{
    if keys_only{return json!(key);}
    json!({"key":key,"pin":plan["pin"],"action":plan["action"],"restore":!plan["acceptedReceipt"].is_null(),
        "nativeIdentity":plan["identity"],"previousResource":plan["source"]["resource"]})
}
fn live_retained_handle(source:&Value,now:u64,generation:u64)->bool{
    let handle=&source["resource"];
    source["notBefore"].as_u64().is_some_and(|value|value<=now)&&
        source["expires"].as_u64().is_some_and(|value|value>now)&&
        handle["generation"].as_u64()==Some(generation)&&
        handle["lease"].as_str().is_some_and(|value|!value.is_empty())&&
        handle["lease_epoch"].as_u64().is_some()
}
fn live_source(expiry:u64)->Result<()>{
    if std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs()>=expiry{
        return Err("E_REVOKED: current original research grant expired".into());
    }Ok(())
}
// Plan contiguous windows over the ORIGINAL Unicode scalar stream. A
// structural boundary is lexical, not a claim that the source is true,
// syntactically complete, or a separately decoded document. Oversized
// records/tokens remain fully covered, explicitly as split fragments.
struct TextWindowPlan{
    format:&'static str,maximum:u64,limit:u64,start:u64,position:u64,boundary:u64,
    quote:bool,escaped:bool,tag:bool,tag_quote:Option<char>,rows:Vec<Value>,
}
impl TextWindowPlan{
    fn new(mime:&str,maximum:u64,limit:u64)->Result<Self>{
        if maximum==0||limit==0{return Err("E_RESOURCE: positive research text window limits".into());}
        let format=match mime{
            "text/csv"|"text/tab-separated-values"=>"delimited-records",
            "application/json"|"application/x-ndjson"=>"json-lexical",
            "text/html"|"application/xhtml+xml"|"application/xml"|"text/xml"=>"markup-lexical",
            "text/markdown"=>"markdown-lines",_=>"literal-lines",
        };
        Ok(Self{format,maximum,limit,start:0,position:0,boundary:0,quote:false,escaped:false,tag:false,tag_quote:None,rows:Vec::new()})
    }
    fn push(&mut self,end:u64,kind:&str,b:&mut Budget<'_>)->Result<()>{
        b.branch()?;
        if end<=self.start||end-self.start>self.maximum||self.rows.len()as u64>=self.limit||
            (self.rows.len()as u64+1).saturating_mul(384)>b.limits.memory_bytes/8{
            return Err("E_RESOURCE_EXHAUSTED: complete structured text exceeds the native research window frontier".into());
        }
        self.rows.push(json!({"startScalar":self.start,"endScalar":end,"sourceStructure":{"format":self.format,"endBoundary":kind,"lexicalOnly":true}}));
        self.start=end;Ok(())
    }
    fn consume(&mut self,text:&str,b:&mut Budget<'_>)->Result<()>{
        for ch in text.chars(){
            b.charge(1,0)?;
            // Emit before consuming another scalar; a boundary exactly at
            // the limit remains usable. Never omit or duplicate a scalar.
            if self.position-self.start==self.maximum{
                let end=if self.boundary>self.start{self.boundary}else{self.position};
                let kind=if end==self.boundary{"lexical-boundary"}else{"bounded-fragment"};
                self.push(end,kind,b)?;
            }
            self.position=self.position.checked_add(1).ok_or("E_LIMIT: text scalar extent")?;
            let boundary=match self.format{
                "delimited-records"=>{
                    // Doubled quotes toggle twice, without treating a
                    // newline inside a quoted field as a record delimiter.
                    if ch=='"'{self.quote=!self.quote;}
                    ch=='\n'&&!self.quote
                },
                "json-lexical"=>{
                    if self.quote{
                        if self.escaped{self.escaped=false;}else if ch=='\\'{self.escaped=true;}else if ch=='"'{self.quote=false;}
                        false
                    }else if ch=='"'{self.quote=true;false}else{matches!(ch,','|'}'|']'|'\n')}
                },
                "markup-lexical"=>{
                    // Quoted attributes cannot terminate a tag. Do not
                    // resolve entities, execute markup, or invent text spans.
                    if self.tag{
                        if let Some(q)=self.tag_quote{if ch==q{self.tag_quote=None;}false}
                        else if matches!(ch,'"'|'\''){self.tag_quote=Some(ch);false}
                        else if ch=='>'{self.tag=false;true}else{false}
                    }else if ch=='<'{self.tag=true;false}else{ch=='\n'}
                },
                _=>ch=='\n',
            };
            if boundary{self.boundary=self.position;}
        }Ok(())
    }
    fn finish(mut self,b:&mut Budget<'_>)->Result<Value>{
        if self.position==0{return Err("E_EVIDENCE: complete nonempty UTF-8 research original required".into());}
        if self.start<self.position{
            self.push(self.position,"original-end",b)?;
        }
        Ok(json!(self.rows))
    }
}
#[cfg(test)]
mod future_structured_text_windows{
    use super::*;
    #[test]fn literal_structure_windows_never_omit_or_duplicate_unicode_scalars(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let source="a,\"é\n日\"\nb,2\nc,3\n";
        let mut planner=TextWindowPlan::new("text/csv",9,16).unwrap();
        for ch in source.chars(){planner.consume(&ch.to_string(),&mut b).unwrap();}
        let rows=planner.finish(&mut b).unwrap();let mut end=0;
        for row in rows.as_array().unwrap(){
            assert_eq!(row["startScalar"],json!(end));
            let next=row["endScalar"].as_u64().unwrap();assert!(next>end&&next-end<=9);end=next;
            assert_eq!(row["sourceStructure"]["format"],"delimited-records");
        }
        assert_eq!(end,source.chars().count()as u64);
    }
}
fn text_windows(session:&NativeSession,handle:&Value,bytes:u64,window:u64,limit:u64,expiry:u64,b:&mut Budget<'_>)->Result<Value>{
    let snapshot=PackageSnapshot::new(session.source_at(operative::field(handle,"namespace")?,operative::field(handle,"revision")?)?);
    let id=operative::field(handle,"object")?;
    let record=snapshot.record("objects",id,b)?.ok_or("E_INTEGRITY: captured text resource")?;
    let resource=&record["payload"];
    if record["type"]!="native:resource"||resource["size"]!=bytes||!resource["mime"].as_str().is_some_and(crate::native_session::input::research_text_mime){return Err("E_INTEGRITY: exact native textual original".into());}
    let block=(1u64<<20).min(b.limits.memory_bytes/32).min(b.limits.output_bytes);
    if block<4096{return Err("E_RESOURCE_EXHAUSTED: native UTF-8 research window".into());}
    let mut offset=0u64;let mut carry=Vec::<u8>::new();
    let mut plan=TextWindowPlan::new(operative::field(resource,"mime")?,window,limit)?;
    while offset<bytes{
        b.check()?;live_source(expiry)?;let end=offset.saturating_add(block).min(bytes);
        let chunk=read_resource(&snapshot,resource,offset,end,b)?;
        carry.extend_from_slice(&chunk);
        let valid=match std::str::from_utf8(&carry){
            Ok(_)=>carry.len(),
            Err(error) if error.error_len().is_none()=>error.valid_up_to(),
            Err(_)=>return Err("E_TYPE: source is not exact UTF-8 text".into()),
        };
        let text=std::str::from_utf8(&carry[..valid])?;
        plan.consume(text,b)?;
        carry=carry[valid..].to_vec();offset=end;
    }
    live_source(expiry)?;
    if !carry.is_empty(){return Err("E_EVIDENCE: complete UTF-8 research original required".into());}
    plan.finish(b)
}
impl NativeSession{
    pub(super) fn research_capture_plan(&self,c:&Value,s:&mut Value,action:&Value,key:&str,b:&mut Budget<'_>)->Result<()>{
        if action["kind"]!="acquire"||(c["nexusOriginalCapture"].is_null()&&c["webOriginalCapture"].is_null()){return Ok(());}
        let hit=selected_discovery(s,action)?;
        // Other authorized research transports retain their original contract.
        // Never reinterpret a web locator as a Nexus asset by name.
        if hit["originalPin"].is_null(){return Ok(());}
        let pin=hit["originalPin"].clone();let group=hit["sourceGroup"].clone();
        check_pin(c,action,hit,&pin)?;
        if s["capturePlans"].is_null(){s["capturePlans"]=json!({});}
        if s["capturePlans"].get(key).is_some(){return Err("E_CONFLICT: original research capture identity already reserved".into());}
        b.charge(1,0)?;let namespace=NamespaceId::mint()?;
        let identity=json!({"namespace":namespace.to_string(),"object":SemanticId::mint(namespace)?.to_string(),
            "metadata":SemanticId::mint(namespace)?.to_string(),"chunkBytes":capture_grant(c,&pin)?["chunkBytes"]});
        object(s,"capturePlans")?.insert(key.to_owned(),json!({"key":key,"action":action,"pin":pin,"sourceGroup":group,"identity":identity,
            "source":null,"receipt":null,"acceptedReceipt":null}));
        Ok(())
    }
    fn research_reader_live(&self,source:&Value,provider:&Value,now:u64)->Result<bool>{
        // Old private captures have no recipient leaf. Restore the exact
        // immutable source under current host rights rather than borrowing
        // E09's clip in a different recipient.
        if source.get("readerResource").is_none(){return Ok(false);}
        let handle=reader_resource(source)?;
        let caller=operative::field(provider,"namespace")?;
        let key=(caller.to_owned(),operative::field(provider,"revision")?.to_owned(),
            operative::field(handle,"namespace")?.to_owned(),operative::field(handle,"revision")?.to_owned());
        let id=operative::field(handle,"lease")?;
        let book=self.leases.lock().map_err(|_|"E_INTERNAL: original reader book")?;
        if handle["generation"].as_u64()!=Some(book.generation())||
            (book.usage(id).is_ok()&&book.authorize(id,caller,"query",now).is_err()){return Ok(false);}
        let clips=self.clips.lock().map_err(|_|"E_INTERNAL: original reader clip")?;
        Ok(clips.get(&key).is_some_and(|policy|policy["activeLease"]==id&&policy["object"]==handle["object"]))
    }
    pub(super) fn research_capture_requirements(&self,s:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.research_recovery_frontier(s,b,false)
    }
    pub(super) fn research_capture_recovery_keys(&self,s:&Value,b:&mut Budget<'_>)->Result<Value>{
        self.research_recovery_frontier(s,b,true)
    }
    fn research_recovery_frontier(&self,s:&Value,b:&mut Budget<'_>,keys_only:bool)->Result<Value>{
        let now=self.now.max(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_secs());
        let generation=self.leases.lock().map_err(|_|"E_INTERNAL: original research handle registry")?.generation();
        let mut required=Vec::new();
        if let Some(plans)=s["capturePlans"].as_object(){
            for(key,plan)in plans{
                b.branch()?;
                let pending=s["phase"]=="awaiting-host"&&s["pending"]["digest"]==key.as_str();
                if !pending&&!restoring(s,plan){continue;}
                let source=&plan["source"];
                let configuration=self.task_runtime.as_ref().and_then(|v|v.get("research"));
                let construction_needed=configuration.is_some_and(|c|construction_authorized(c,s,plan))&&
                    source["constructionGrantExpires"].as_u64().is_none_or(|n|n<=now);
                // A still-mounted original is not necessarily usable:
                // native revocation or releasing an unrelated input fences
                // all previous application handles. Announce the existing
                // signed restore rather than stalling in the next consumer.
                // Also bind the currently active clip: replacing the lease on
                // the same mounted revision need not revoke the former ID.
                let live=!construction_needed&&live_retained_handle(source,now,generation)&&
                    self.live_linked_source_hint(source,now)?;
                let available=if live&&!post_submission(s){
                    if let Some(reader)=configuration.and_then(|c|capture_reader(c,plan)){
                        self.research_reader_live(source,reader,now)?
                    }else{true}
                }else{live};
                if !available{required.push(recovery_projection(key,plan,keys_only));}
            }
        }
        Ok(json!(required))
    }
    pub(super) fn research_source_preflight(&self,c:&Value,s:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let key=label(q,"captureKey",64)?;Digest::from_str(&key)?;
        let plan=s["capturePlans"].get(&key).ok_or("E_PERMISSION: exact reserved original research capture")?;
        let pending=s["phase"]=="awaiting-host"&&s["pending"]["digest"]==key;
        let restoring=restoring(s,plan);
        if !pending&&!restoring{return Err("E_STATE: source retrieval is outside the live research frontier".into());}
        let _=capture_grant(c,&plan["pin"])?;
        let body=json!({"run":s["id"],"scope":s["scope"],"sequence":s["sequence"],"captureKey":key,"pin":plan["pin"],"nativeIdentity":plan["identity"],"constructionAuthorized":construction_authorized(c,s,plan)});
        let digest=operative::digest("nexus-research-source-preflight",&body)?;
        let verified=if q["proof"].is_null(){false}else{
            b.charge(6_400_000,0)?;
            verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-source-preflight",&body,&q["proof"])?;
            true
        };
        let result=json!({"body":body,"digest":digest,"issuer":c["hostIssuer"],"verifiedHostKey":verified});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn research_capture_digest(&self,c:&Value,s:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
        let key=label(q,"captureKey",64)?;Digest::from_str(&key)?;
        let plan=s["capturePlans"].get(&key).ok_or("E_PERMISSION: exact reserved original research capture")?;
        let pending=s["phase"]=="awaiting-host"&&s["pending"]["digest"]==key;
        let restoring=restoring(s,plan);
        if !pending&&!restoring{return Err("E_STATE: original capture is outside the live research frontier".into());}
        let receipt=&q["sourceReceipt"];
        if receipt["purpose"]!="research"||discovery_pin(receipt)?!=plan["pin"]||
            (plan["source"].is_object()&&receipt["originalSha256"]!=plan["source"]["sha256"]){
            return Err("E_AUTHORITY: renewed original receipt changed its frozen research source".into());
        }
        let expiry=positive(receipt,"expiresAtEpochMs",u64::MAX)?;
        let now=std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)?.as_millis();
        if expiry as u128<=now{return Err("E_REVOKED: exact original research grant expired".into());}
        let _=capture_grant(c,&plan["pin"])?;
        if web_pin(receipt){
            if receipt["sourceKind"]=="HTTPS-PINNED"&&receipt["remoteSha256"]!=receipt["originalSha256"]{return Err("E_INTEGRITY: captured HTTPS original differs from independently enrolled digest".into());}
            let provider=web_provider(c,&plan["pin"])?;
            if receipt["rightsReference"]!=provider["researchRightsReference"]||expiry>positive(provider,"expiresAtEpochMs",u64::MAX)?{
                return Err("E_PERMISSION: web acquisition cannot extend the actual opening research rights".into());
            }
        }
        let construction=&q["constructionReceipt"];
        if !construction.is_null(){
            if !construction_authorized(c,s,plan)||construction["purpose"]!="construct_owned_file"||
                discovery_pin(construction)?!=plan["pin"]||construction["originalSha256"]!=receipt["originalSha256"]{
                return Err("E_PERMISSION: separate provider construction grant must bind the same approved original".into());
            }
            if positive(construction,"expiresAtEpochMs",u64::MAX)? as u128<=now{return Err("E_REVOKED: construction grant expired".into());}
            if web_pin(construction){
                let provider=web_provider(c,&plan["pin"])?;
                if construction["rightsReference"]!=provider["constructionRightsReference"]||positive(construction,"expiresAtEpochMs",u64::MAX)?>positive(provider,"expiresAtEpochMs",u64::MAX)?{
                    return Err("E_PERMISSION: web construction rights are not implied by retrieval".into());
                }
            }
            b.charge(crate::native_program::value_bytes(construction,b.limits.memory_bytes,0)?.saturating_mul(4),0)?;
        }
        b.charge(crate::native_program::value_bytes(receipt,b.limits.memory_bytes,0)?.saturating_mul(4),0)?;
        let body=json!({"run":s["id"],"scope":s["scope"],"sequence":s["sequence"],"captureKey":key,"pin":plan["pin"],
            "nativeIdentity":plan["identity"],"grantDigest":operative::digest("nexus-source-live-grant",receipt)?,
            "constructionGrantDigest":if construction.is_null(){Value::Null}else{json!(operative::digest("nexus-source-construction-grant",construction)?)}});
        let digest=operative::digest("nexus-research-capture",&body)?;
        let result=json!({"body":body,"digest":digest,"issuer":c["hostIssuer"],"signatureRequired":true});
        b.output(&result)?;Ok(result)
    }
    pub(super) fn research_capture_original(&mut self,c:&Value,work:&Work,s:&mut Value,q:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let challenge=self.research_capture_digest(c,s,q,b)?;
        b.charge(6_400_000,0)?;
        verify_statement(&self.trust,operative::field(c,"hostIssuer")?,"nexus-research-capture",&challenge["body"],&q["proof"])?;
        let key=label(q,"captureKey",64)?;let plan=s["capturePlans"][&key].clone();let g=capture_grant(c,&plan["pin"])?;
        let identity=&plan["identity"];let pin=&plan["pin"];let original_sha=&q["sourceReceipt"]["originalSha256"];
        let namespace=NamespaceId::from_str(operative::field(identity,"namespace")?)?;
        let object_id=SemanticId::from_str(operative::field(identity,"object")?)?;
        let metadata=SemanticId::from_str(operative::field(identity,"metadata")?)?;
        let path=work.root.join(format!("source-{namespace}.asterion"));
        let descriptor=label(q,"path",128)?;
        if !descriptor.strip_prefix("/proc/self/fd/").is_some_and(|v|v.bytes().all(|b|b.is_ascii_digit())&&v.parse::<i32>().is_ok_and(|n|n>=3)){
            return Err("E_PERMISSION: a live host-granted original descriptor is required".into());
        }
        let total_limit=positive(c,"maximumOriginalBytes",1<<34)?;
        let bytes=positive(pin,"originalBytes",total_limit)?;
        if plan["acceptedReceipt"].is_null(){
            if array(s,"acquired",4096)?.len()as u64>=positive(c,"maximumSources",4096)?{
                return Err("E_LIMIT: research original-source frontier exhausted before capture".into());
            }
            let mut total=bytes;
            for row in array(s,"acquired",4096)?{
                total=total.checked_add(positive(&row["source"],"bytes",total_limit)?).ok_or("E_LIMIT: cumulative original extent")?;
            }
            if total>total_limit{return Err("E_RESOURCE: cumulative original-source grant exhausted before capture".into());}
        }
        let maximum=positive(g,"maximumCacheBytes",1<<36)?;
        let mut used=0u64;
        for entry in std::fs::read_dir(&work.root)?{
            b.branch()?;let entry=entry?;
            if !entry.file_name().to_string_lossy().starts_with("source-"){continue;}
            if !entry.file_type()?.is_file(){return Err("E_PERMISSION: private research source cache contains a special file".into());}
            used=used.checked_add(entry.metadata()?.len()).ok_or("E_LIMIT: private research source cache")?;
        }
        let chunk=positive(identity,"chunkBytes",1<<20)?;
        let available=if path.exists(){std::fs::symlink_metadata(&path)?.len()}else{
            let remaining=maximum.checked_sub(used).filter(|n|*n>bytes).ok_or("E_RESOURCE_EXHAUSTED: retained research source cache")?;
            let metadata_bytes=crate::native_program::value_bytes(pin,b.limits.memory_bytes,0)?;
            let estimate=bytes.checked_add(bytes.div_ceil(chunk).checked_mul(8192).ok_or("E_LIMIT: source chunk index")?)
                .and_then(|n|n.checked_add(metadata_bytes.checked_mul(16)?)).and_then(|n|n.checked_add(262144))
                .ok_or("E_LIMIT: retained original physical extent")?.min(remaining);
            work.admit_growth(estimate,b)?;estimate
        };
        let capture=crate::native_session::input::Capture{namespace,object:object_id,metadata,path,chunk_bytes:chunk,
            maximum_file_bytes:available,maximum_work:positive(g,"maximumReadWork",u64::MAX)?,
            expected_revision:plan["source"]["resource"]["revision"].as_str().map(str::to_owned)};
        let request=json!({"path":descriptor,"mime":pin["mime"],"filename":pin["assetId"],"maximumBytes":bytes,
            "expectedBytes":bytes,"expectedSha256":original_sha,"sourceReceipt":q["sourceReceipt"],"purpose":"Authenticated native research original"});
        // No specialist grant during post-submission construction renewal.
        let reader=if post_submission(s){None}else{capture_reader(c,&plan)};
        let actual=self.import_scoped_original(&request,b,cancel,Some(&capture),reader)?;
        let handle=exact_handle(&actual);
        let old=&plan["source"];
        if old.is_object()&&!same_resource(&old["resource"],&handle){return Err("E_INTEGRITY: restored original native identity changed".into());}
        let mut source=json!({"sha256":original_sha,"bytes":bytes,"mime":pin["mime"],"sourceGroup":plan["sourceGroup"],
            "sourceGroups":pin["sourceGroups"],"groups":groups(pin)?,"resource":handle,"rightsReceipt":challenge["body"]["grantDigest"],
            "notBefore":self.now,"expires":actual["sourceGrantExpires"],"purposes":["research"],"locale":s["objective"]["locale"],
            "provenance":pin,"metadataObject":actual["metadataObject"],"metadataDigest":actual["metadataDigest"]});
        if reader.is_some(){
            source["readerResource"]=actual["readerResource"].clone();
            reader_resource(&source)?;
        }
        if !q["constructionReceipt"].is_null(){
            let expiry=positive(&q["constructionReceipt"],"expiresAtEpochMs",u64::MAX)?/1000;
            let research_expiry=positive(&source,"expires",u64::MAX)?;
            live_source(expiry)?;
            source["researchGrantExpires"]=json!(research_expiry);
            source["constructionGrantExpires"]=json!(expiry);
            source["expires"]=json!(expiry.min(research_expiry));
            source["purposes"]=json!(["research","construct_owned_file"]);
            source["rightsReceipt"]=challenge["digest"].clone();
        }
        if plan["action"]["media"]=="text"{
            if old["windows"].is_array(){source["windows"]=old["windows"].clone();}
            else{
                let maximum=positive(c,"maximumWindows",4096)?;
                let remaining=maximum.saturating_sub(array(s,"windows",maximum)?.len()as u64);
                source["windows"]=text_windows(self,&handle,bytes,positive(g,"maximumTextWindowScalars",65536)?,remaining,
                    actual["sourceGrantExpires"].as_u64().ok_or("E_INTEGRITY: captured original grant extent")?,b)?;
            }
            source["proofHandles"]=json!([]);
        }
        // Keep original receipt and any prior observation intact as historical
        // evidence. Only current resource capabilities and rights are renewed.
        if !plan["acceptedReceipt"].is_null(){
            self.research_refresh_captured(s,&plan,&source,b)?;
        }
        let entry=s["capturePlans"].get_mut(&key).ok_or("E_INTEGRITY: retained capture plan")?;
        if entry["receipt"].is_object(){
            let prior=entry["receipt"].clone();
            if entry["receiptHistory"].is_null(){entry["receiptHistory"]=json!([]);}
            append(entry,"receiptHistory",prior)?;
        }
        entry["source"]=source.clone();
        entry["receipt"]=json!({"body":challenge["body"],"proof":q["proof"],"providerReceipt":q["sourceReceipt"],"constructionReceipt":q["constructionReceipt"]});
        s["sourceRecovery"]=self.research_capture_recovery_keys(s,b)?;
        let result=json!({"protocol":"asterion.native-research-original/1","run":s["id"],"captureKey":key,"source":source,
            "retainedNativeBytes":actual["retainedNativeBytes"],"canonicalWrite":false,"identityVerified":false});
        Ok(result)
    }
    fn research_refresh_captured(&self,s:&mut Value,plan:&Value,source:&Value,b:&mut Budget<'_>)->Result<()>{
        let old=&plan["source"];
        if old==source{return Ok(());}
        let receipt=&plan["acceptedReceipt"];let previous=&old["resource"];
        if let Some(acquired)=s["acquired"].as_array_mut(){
            let row=acquired.iter_mut().find(|r|r["receipt"]==*receipt).ok_or("E_INTEGRITY: retained accepted original capture")?;
            if !same_resource(&row["source"]["resource"],&source["resource"]){return Err("E_INTEGRITY: cannot retarget accepted research original".into());}
            row["source"]=source.clone();
        }else{return Err("E_INTEGRITY: retained research originals".into());}
        if post_submission(s){s["constructionQueueRenewalRequired"]=json!(true);return Ok(());}
        let changed_handle=previous!=&source["resource"]||old["readerResource"]!=source["readerResource"];
        s["recoveryRequiresReplan"]=json!(true);
        if s["phase"]=="review"{s["phase"]=json!("investigating");}
        if changed_handle{
            if let Some(windows)=s["windows"].as_array_mut(){for row in windows{b.branch()?;if same_resource(&row["source"],previous){row["source"]=reader_resource(source)?.clone();}}}
            let mut historical=Vec::new();
            if let Some(portraits)=s["portraits"].as_object_mut(){for rows in portraits.values_mut(){
                if let Some(rows)=rows.as_array_mut(){for row in rows{
                    b.branch()?;
                    if row["receipt"]==*receipt{
                        historical.push(row.clone());*row=json!({"source":source,"receipt":receipt,"identityVerified":false});
                    }
                }}
            }}
            if !historical.is_empty(){if s["priorPortraitWitnesses"].is_null(){s["priorPortraitWitnesses"]=json!([]);}
                for witness in historical{append(s,"priorPortraitWitnesses",witness)?;}}
            if plan["action"]["media"]=="text"{s["needsReconciliation"]=json!(true);}

        }else if let Some(portraits)=s["portraits"].as_object_mut(){for rows in portraits.values_mut(){
            if let Some(rows)=rows.as_array_mut(){for row in rows{if row["receipt"]==*receipt{row["source"]=source.clone();}}}
        }}
        Ok(())
    }
}
#[cfg(test)]
mod future_capture_fixtures{
    use super::*;
    #[test]fn shared_portrait_reuse_requires_exact_live_original_and_distinct_attribution(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let hash="cd".repeat(32);
        let hit=json!({"locator":"https://example.test/original","sourceGroup":"work","originalPin":{"assetRevision":"first"}});
        let s=json!({"acquired":[{"media":"image","locator":hit["locator"],"receipt":"prior",
            "source":{"sourceGroup":"work","provenance":hit["originalPin"],"sha256":hash,
            "notBefore":9,"expires":12,"purposes":["research"]}}]});
        let mut candidate=json!({"portraits":[],"portraitAttributionConflicts":[],"portraitAttributions":[
            {"role":"portraitAttribution","contested":false,"lineage":{"status":"pinned"},
            "identityBinding":"exact-original-mention","exactReference":hash}]});
        assert!(reusable_image(&s,&candidate,&hit,10,&mut b).unwrap().is_some());
        assert!(reusable_image(&s,&candidate,&hit,12,&mut b).unwrap().is_none());
        let mut changed=hit.clone();changed["originalPin"]["assetRevision"]=json!("second");
        assert!(reusable_image(&s,&candidate,&changed,10,&mut b).unwrap().is_none());
        candidate["portraitAttributions"][0]["exactReference"]=json!("similar title");
        assert!(reusable_image(&s,&candidate,&hit,10,&mut b).unwrap().is_none());
        candidate["portraitAttributions"][0]["exactReference"]=hit["locator"].clone();
        candidate["portraits"]=json!([{"receipt":"prior"}]);
        assert!(reusable_image(&s,&candidate,&hit,10,&mut b).unwrap().is_none());
    }
    #[test]fn read_only_recovery_status_binds_exactly_the_full_capture_requirement_key(){
        let mut plan=json!({"pin":{"originalSha256":"retained-exact"},"action":{"media":"image"},
            "identity":{"object":"original-object"},"source":{"resource":{"lease":"historical"}}});
        assert_eq!(recovery_projection("current-key",&plan,true),"current-key");
        assert_eq!(recovery_projection("current-key",&plan,false)["key"],"current-key");
        assert_eq!(recovery_projection("current-key",&plan,false)["restore"],false);
        plan["acceptedReceipt"]=json!("accepted-exact");
        let full=recovery_projection("current-key",&plan,false);
        assert_eq!(full["restore"],true);
        assert_eq!(full["previousResource"]["lease"],"historical");
        assert_eq!(recovery_projection("current-key",&plan,true),"current-key");
    }
    #[test]fn unrelated_native_lease_change_reopens_retained_research_source_frontier(){
        let mut book=operative::leases::LeaseBook::default();
        let source=json!({"notBefore":20,"expires":40,"resource":{"namespace":"unchanged-owner",
            "revision":"unchanged-revision","lease":"exact-signed-original","lease_epoch":0,"generation":0}});
        assert!(live_retained_handle(&source,30,book.generation()));
        book.invalidate_handles().unwrap();
        assert!(!live_retained_handle(&source,30,book.generation()));
        let mut restored=source.clone();
        restored["resource"]["generation"]=json!(book.generation());
        assert!(live_retained_handle(&restored,30,book.generation()));
        assert!(!live_retained_handle(&restored,40,book.generation()));
        assert!(!live_retained_handle(&restored,19,book.generation()));
    }
    #[test]fn nexus_structured_location_is_not_independent_work_lineage(){
        let mut pin=json!({"contract":"asterion.nexus-corpus/1","sourceGroups":[
            {"collectionId":"collection","kind":"registry-all","sourceIdentity":"location"}]});
        assert!(groups(&pin).is_err());
        pin["provenance"]=json!({"sourceWork":"work-1"});
        pin["groups"]=json!(["subject-1"]);
        let actual=groups(&pin).unwrap();
        assert_eq!(actual.len(),2);assert!(actual.contains("work-1"));assert!(actual.contains("subject-1"));
        assert!(!actual.contains("collection"));assert!(!actual.contains("location"));
    }
    #[test]fn only_the_frozen_reviewed_occurrence_may_receive_a_construction_grant(){
        let configuration=json!({"nexusOriginalCapture":{"snapshots":[{"id":"snapshot","revision":"source-revision",
            "taxonomyRevision":"K07-pin","constructionAuthorized":true}]}});
        let resource=json!({"namespace":"native","revision":"exact","object":"portrait","lease":"research-only"});
        let mut plan=json!({"action":{"media":"image"},"pin":{"snapshotId":"snapshot","snapshotRevision":"source-revision","taxonomyRevision":"K07-pin"},
            "acceptedReceipt":"one-exact-occurrence","source":{"sha256":"same-image-bytes","bytes":42,"mime":"image/png","groups":["original-work"],"resource":resource}});
        let mut state=json!({"phase":"review","id":"research-child","owner":"creator","baseline":"E09-pin","scope":"scope",
            "submission":{"body":{"ownerAuthorized":true,"run":"research-child","producer":"creator","revision":"E09-pin","scope":"scope",
            "decisions":[{"decision":"include","identityChoice":{"portraitReview":{"state":"native-identity-verified","sha256":"same-image-bytes",
            "receipt":"one-exact-occurrence","ownerInspection":{"resource":resource}}}}]}}});
        assert!(restoring(&state,&plan));assert!(!construction_authorized(&configuration,&state,&plan));
        state["phase"]=json!("approved");assert!(construction_authorized(&configuration,&state,&plan));
        let mut additional=plan.clone();
        additional["source"]["sha256"]=json!("another-original");
        additional["source"]["resource"]["object"]=json!("another-portrait");
        additional["acceptedReceipt"]=json!("additional-exact-occurrence");
        assert!(!construction_authorized(&configuration,&state,&additional));
        state["submission"]["body"]["decisions"][0]["identityChoice"]["supportingPortraitReviews"]=json!([{
            "state":"native-identity-verified","sha256":"another-original","receipt":"additional-exact-occurrence",
            "ownerInspection":{"resource":additional["source"]["resource"]}}]);
        assert!(construction_authorized(&configuration,&state,&additional));
        additional["acceptedReceipt"]=json!("different-additional-occurrence");
        assert!(!construction_authorized(&configuration,&state,&additional));
        plan["acceptedReceipt"]=json!("different-same-byte-original");
        assert!(!construction_authorized(&configuration,&state,&plan));
        plan["acceptedReceipt"]=json!("one-exact-occurrence");plan["source"]["resource"]["lease"]=json!("renewed-research");
        assert!(construction_authorized(&configuration,&state,&plan));
        state["admission"]=json!({"constructionQueue":{"body":{"sourceBindings":{}}}});
        assert!(!construction_authorized(&configuration,&state,&plan));
        state["admission"]["constructionQueue"]["body"]["sourceBindings"]["same-image-bytes"]=json!({"researchReceipt":"one-exact-occurrence",
            "modality":"image","sha256":"same-image-bytes","bytes":42,"mime":"image/png","groups":["original-work"],
            "namespace":"native","revision":"exact","object":"portrait"});
        assert!(construction_authorized(&configuration,&state,&plan));
        plan["source"]["resource"]["object"]=json!("other-native-object");
        assert!(!construction_authorized(&configuration,&state,&plan));
    }
    #[test]fn approved_factual_original_must_remain_one_exact_retained_occurrence(){
        let plan=json!({"action":{"media":"text"},"acceptedReceipt":"exact-text","source":{"sha256":"factual-source"}});
        let mut state=json!({"phase":"submitted","id":"research","owner":"creator","baseline":"E09-pin","scope":"scope",
            "acquired":[{"receipt":"exact-text","media":"text","source":{"sha256":"factual-source"}}],
            "submission":{"body":{"ownerAuthorized":true,"run":"research","producer":"creator","revision":"E09-pin","scope":"scope",
            "decisions":[{"decision":"include","candidate":{"evidence":[{"sourceSha256":"factual-source","contested":false}]}}]}}});
        assert!(approved_original(&state,&plan));
        state["acquired"].as_array_mut().unwrap().push(json!({"receipt":"same-bytes-other","media":"text","source":{"sha256":"factual-source"}}));
        assert!(!approved_original(&state,&plan));
    }
    #[test]fn lease_refresh_never_changes_original_identity(){
        let a=json!({"namespace":"n","revision":"r","object":"o","lease":"old"});
        let mut b=a.clone();b["lease"]=json!("renewed");assert!(same_resource(&a,&b));
        b["revision"]=json!("substitution");assert!(!same_resource(&a,&b));
    }
}
