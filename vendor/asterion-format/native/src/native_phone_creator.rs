//! Independent K03 production. Compare a real, privately signed composition
//! through one fixed E01 consumer, with both absence and an approved separate
//! competing composition. Only the independent observer opens the reference.
use super::*;
use crate::native_session::NativeSession;

pub(super) const PROPOSALS:&str="preserve-all-seven-creator-proposals";
const KINDS:[&str;7]=["K01","K02","K03","K04","K05","K06","K07"];
const AXES:[&str;5]=["unreachableNodes","duplicateKeys","missingPaths","contradictedValues","failedRelations"];

fn packet(row:&Value)->Result<&[Value]>{
    let rows=row["creatorProposals"].as_array().filter(|v|v.len()==KINDS.len())
        .ok_or("E_INCOMPLETE: Creator needs seven independently labelled proposals")?;
    for (sample,kind) in rows.iter().zip(KINDS){
        if sample.as_object().is_none_or(|v|v.len()!=2)||sample["case"].as_object().is_none_or(|v|v.len()!=3)||
            sample["case"]["argument"]!=kind||!sample["case"]["utterance"].is_string()||
            !sample["case"]["brief"].is_string()||!sample["target"].is_array(){
            return Err("E_EVIDENCE: exact ordered Creator proposal tasks and independent answers".into())
        }
    }
    Ok(rows)
}

pub(super) fn proposals(rows:&[Value])->Result<bool>{
    if !rows.iter().any(|r|r.get("creatorProposals").is_some()){return Ok(false)}
    for row in rows{packet(row)?;}
    Ok(true)
}

// Keep the request commitment separate from expected interpretation and
// private reference answers, exactly as for the Illustration controls.
pub(super) fn proposal_evidence(row:&Value,input:&str,source:&str)->Result<(String,String)>{
    let requests=packet(row)?.iter().map(|sample|&sample["case"]["utterance"]).collect::<Vec<_>>();
    let joined=operative::digest("phone-creator-requests/1",&json!([input,requests]))?;
    let evidence=operative::digest("phone-creator-held/1",&json!([source,joined,row["creatorProposals"]]))?;
    Ok((evidence,joined))
}

// Every derivative has its own independent literal and relationship test.
// The derivative tag itself is named by the caller and is not an answer.
fn assertions(sample:&Value)->Result<()>{
    let claims=sample["target"].as_array().ok_or("E_EVIDENCE: labelled Creator assertions")?;
    let mut literal=false;let mut relation=false;
    for fact in claims{
        if ["path","related","operand"].iter().any(|key|fact[*key][0]=="derivative"){
            return Err("E_EVIDENCE: the requested Knowledge kind is not a hidden fact".into())
        }
        if fact.get("related").is_some(){
            if fact.get("literal").is_some()||fact.get("operand").is_some()&&fact["operand"]==fact["related"]{
                return Err("E_EVIDENCE: distinct operands and unambiguous relationship required".into())
            }
            relation=true;
        }else if fact["literal"].as_str().is_some_and(|s|!s.trim().is_empty()){literal=true;}
    }
    if !literal||!relation{return Err("E_EVIDENCE: include an independent value and relationship for every proposal".into())}
    Ok(())
}

fn proposal_markers(a:&Authority,row:&Value,excluded:&BTreeSet<String>,reserved:&mut BTreeSet<String>,
                    keys:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
    let scope=modalities::scope("E09")?;
    for sample in packet(row)?{
        let (markers,relation)=modalities::admit(&scope,sample,a,excluded,reserved,b)?;
        assertions(sample)?;
        if !relation{return Err("E_EVIDENCE: independent proposal relationship required".into())}
        let request=operative::field(&sample["case"],"utterance")?;
        b.charge(request.len()as u64*8+128,0)?;
        let clean=normalized(request);
        let tag=hash(clean.as_bytes());
        if clean.is_empty()||excluded.contains(&tag)||excluded.contains(&hash(request.as_bytes()))||
            !reserved.insert(format!("proposal-request:{tag}")){
            return Err("E_EVIDENCE: unique, unseen Creator proposal request required".into())
        }
        keys.extend(markers);
        keys.insert(format!("text:{tag}"));
        // A Producer must not be handed an old scoped holdout through
        // the wider instrument, even within the same declared family.
        let brief=operative::field(&sample["case"],"brief")?;
        if !reserved.insert(format!("proposal-brief:{}",hash(normalized(brief).as_bytes()))){
            return Err("E_EVIDENCE: repeated proposal instruction".into())
        }
    }
    Ok(())
}

fn observe_proposals(q:&Value,side:&str,row:&Value,index:usize,owner:&Value,b:&mut Budget<'_>,
                     flag:&Arc<AtomicBool>)->Result<Value>{
    let dependency=dependencies(index,width(q));
    let resolver=q["edition"][dependency]["dependencies"].get("E07").and_then(Value::as_str).unwrap_or("");
    let mut receipts=Vec::new();
    for (sample,kind) in packet(row)?.iter().zip(KINDS){
        b.check()?;
        let case=&sample["case"];
        let input=if resolver.is_empty(){
            // Same public controls as ordinary direct Creator production.
            // The separately bound question and assertions stay with the host.
            open(q,side,b)?.phone_edition("E09","",b)?;
            json!({"brief":case["brief"],"argument":kind})
        }else{open(q,dependency,b)?.phone_interpret_proposal(operative::field(case,"utterance")?,resolver,kind,b,flag.clone())?};
        if input!=json!({"brief":case["brief"],"argument":kind}){
            return Err("E_INTERPRETATION: Creator request differs from the frozen proposal task".into())
        }
        let held=crate::native_program::value_bytes(&input,b.limits.memory_bytes,0)?;
        let free=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: Creator request")?;
        let mut receipt=b.with_memory_cap(free,|b|{
            open(q,side,b)?.phone_creator_proposal(owner,&input,&sample["target"],b,flag.clone())
        })?;
        receipt["resolved"]=json!(operative::digest_metered(if resolver.is_empty(){"phone-direct-creator-input/1"}else{"phone-interpreted-input"},&input,&mut |n|b.charge(n,0))?);
        receipts.push(receipt);
    }
    Ok(json!({"resolver":resolver,"deliveries":receipts}))
}

fn failures(row:&Value,receipts:&Value,resolver:&str,b:&mut Budget<'_>)->Result<u64>{
    let deliveries=receipts["deliveries"].as_array().filter(|v|v.len()==KINDS.len())
        .ok_or("E_INCOMPLETE: missing signed Creator proposal observations")?;
    if receipts["resolver"]!=resolver{return Err("E_STALE: Creator proposal interpreter changed".into())}
    let mut count=0u64;let mut distinct=BTreeSet::new();
    for (sample,delivery) in packet(row)?.iter().zip(deliveries){
        let case=&sample["case"];
        let task=json!({"brief":case["brief"],"argument":case["argument"]});
        let resolved=operative::digest_metered(if resolver.is_empty(){"phone-direct-creator-input/1"}else{"phone-interpreted-input"},&task,&mut |n|b.charge(n,0))?;
        let sha=operative::field(delivery,"output")?;
        modalities::physical(sha)?;
        if delivery["kind"]!=case["argument"]||delivery["resolved"]!=resolved||!distinct.insert(sha){
            return Err("E_INTEGRITY: missing, repeated or changed Creator proposal".into())
        }
        let mut failed=false;
        for axis in AXES{
            failed|=delivery["errors"][axis].as_u64().ok_or("E_INCOMPLETE: unsigned proposal error axis")?>0;
        }
        count+=u64::from(failed);
    }
    Ok(count)
}

fn opened(pin:&Value,b:&mut Budget<'_>)->Result<NativeSession>{
    let mut trust=pin["trust"].clone();
    if trust.as_object().is_none_or(|m|m.keys().any(|name|!matches!(name.as_str(),"trustedKeys"|"minimumEpochs"|"revokedKeys"))){
        return Err("E_PERMISSION: isolated downstream opening".into())
    }
    trust["revision"]=pin["revision"].clone();
    trust["preservedBaselineSha256"]=pin["sha256"].clone();
    trust["compute"]=json!(true);
    trust["budget"]=serde_json::to_value(&b.limits)?;
    NativeSession::open_metered(Path::new(operative::field(pin,"file")?),&trust,b)
}

pub(super) fn vector(q:&Value,pins:&BTreeMap<String,String>,b:&mut Budget<'_>)->Result<()>{
    let binding=&q["edition"]["composition"];
    let consumer=&binding["consumer"];
    let competing=&binding["competing"];
    let resolver=operative::field(consumer,"resolver")?;
    let expected_pins=2+usize::from(pins.contains_key("E07"))+usize::from(!resolver.is_empty());
    if binding["issuePrivate"]!=true||binding["schema"]!="nexus.composition-consumer/1"||consumer["profile"]!="E01"||competing["profile"]!="K03"||
        consumer["namespace"]==competing["namespace"]||consumer["namespace"]==q["target"]["namespace"]||
        competing["namespace"]==q["target"]["namespace"]||pins.len()!=expected_pins||
        pins.get("consumer:E01").map(String::as_str)!=Some(operative::field(consumer,"sha256")?)||
        pins.get("consumer:E07").map(String::as_str)!=(if resolver.is_empty(){None}else{Some(resolver)})||
        pins.get("competing:K03").map(String::as_str)!=Some(operative::field(competing,"sha256")?){
        return Err("E_SCOPE: exact composition consumer, interpreter and competing rule".into())
    }
    let session=opened(consumer,b)?;
    session.phone_structure("E01",b)?;
    session.phone_edition("E01",operative::field(consumer,"resolver")?,b)?;
    Ok(())
}

pub(super) fn freeze(q:&Value,excluded:&mut BTreeSet<String>,a:&Authority,b:&mut Budget<'_>,flag:Arc<AtomicBool>)->Result<()>{
    let binding=&q["edition"]["composition"];
    let evaluator=a.key.as_ref().ok_or("E_PERMISSION: independent observer")?.verifying_key().to_bytes();
    for role in ["consumer","competing"]{
        let trust=native_construct::trust(&binding[role]["trust"])?;
        if trust.keys.values().any(|owners|owners.contains(&evaluator)){
            return Err("E_AUTHORITY: downstream controls cannot be the evaluator".into())
        }
    }
    let competing=&binding["competing"];
    opened(competing,b)?.phone_composition_rule(competing,b,flag)?;
    for category in ["consumerEvidence","competingEvidence"]{
        for item in binding[category].as_array().filter(|items|!items.is_empty()).ok_or("E_EVIDENCE: downstream exclusions")?{
            b.charge(128,0)?;
            excluded.insert(item.as_str().filter(|s|!s.is_empty()).ok_or("E_TYPE: known downstream evidence")?.to_owned());
        }
    }
    Ok(())
}

fn original(a:&Authority,sha:&str,b:&mut Budget<'_>)->Result<u64>{
    modalities::physical(sha)?;
    let media=a.root.join("media");
    let dir=media.join("composition");
    let file=dir.join(format!("{sha}.source"));
    if !media.symlink_metadata()?.is_dir()||!dir.symlink_metadata()?.is_dir()||!file.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: isolated original study source required".into())
    }
    let mut input=File::open(file)?;
    let size=input.metadata()?.len();
    let mut left=size;let mut digest=Sha256::new();let mut block=[0u8;32768];
    while left>0{
        let n=left.min(block.len()as u64);b.charge(8*n,n)?;
        input.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
    }
    if size==0||input.metadata()?.len()!=size||format!("{:x}",digest.finalize())!=sha{
        return Err("E_INTEGRITY: changed sealed composition original".into())
    }
    Ok(size)
}

fn study(a:&Authority,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut roots=BTreeSet::new();
    let mut surveys=Vec::new();let mut views=Vec::new();
    let pages=row["study"]["pages"].as_array().filter(|pages|!pages.is_empty()).ok_or("E_INCOMPLETE: composition pages")?;
    let mut held=0u64;let mut source_bytes=0u64;
    for pin in pages{
        let mut page=modalities::media(a,&json!({"media":pin}),b)?;
        let extent=crate::native_program::value_bytes(&page,b.limits.memory_bytes,0)?;
        held=held.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: composition descriptors")?;
        if let Some(bank)=page.get_mut("surveys").and_then(Value::as_array_mut){
            for survey in bank.iter(){
                let sha=operative::field(survey,"sha256")?;
                if !roots.insert(sha.to_owned())||survey["schema"]!="asterion.raster-survey/1"||
                    survey["width"].as_u64().and_then(|w|w.checked_mul(survey["height"].as_u64()?)).filter(|n|*n>0)!=survey["covered"].as_u64()||
                    survey["covered"].as_u64().is_none(){
                    return Err("E_EVIDENCE: complete distinct composition surveys".into())
                }
                source_bytes=source_bytes.checked_add(original(a,sha,b)?).ok_or("E_LIMIT: total study originals")?;
            }
            surveys.append(bank);
        }else if let Some(items)=page.get_mut("originals").and_then(Value::as_array_mut){
            views.append(items);
        }else{return Err("E_TYPE: isolated composition intake".into())}
    }
    let mut selected=BTreeSet::new();
    for image in &views{
        let sha=operative::field(image,"sha256")?;
        if !roots.contains(sha)||!selected.insert(sha.to_owned()){return Err("E_INTEGRITY: unbound composition projection".into())}
    }
    // All newly admitted references have one independently distinct
    // projected observation and one full-resolution survey. Legacy sealed
    // studies that omitted views must be resealed, not silently accepted as
    // full observation. Page count and all held bytes are budgeted above.
    if row["study"]["sourceBytes"]!=source_bytes||selected!=roots||views.len()!=surveys.len()||views.len()<3{
        return Err("E_INCOMPLETE: complete composition source/projection roster required; reseal any historically partial study".into())
    }
    let mut result=json!({});
    result["surveys"]=Value::Array(surveys);result["originals"]=Value::Array(views);
    Ok(result)
}

pub(super) fn markers(a:&Authority,row:&Value,excluded:&BTreeSet<String>,reserved:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let mut keys=BTreeSet::new();
    if row.get("creatorProposals").is_some(){proposal_markers(a,row,excluded,reserved,&mut keys,b)?;}
    for name in ["utterance","brief"]{
        let text=operative::field(&row["consumer"],name)?;
        let normalized=normalized(text);
        let digest=hash(normalized.as_bytes());
        if normalized.is_empty()||excluded.contains(&digest)||excluded.contains(&hash(text.as_bytes()))||
            text.lines().any(|line|line.trim_start().starts_with('@')){
            return Err("E_EVIDENCE: fresh plain consumer request required".into())
        }
        keys.insert(format!("text:{digest}"));
    }
    if row["target"]!="K03"||row["case"]["argument"]!="K03"||row["canvas"].get("rect").is_some()||row["canvas"].get("before").is_some()||
        row["study"]["maximumBytes"].as_u64().is_none_or(|size|size==0||size>b.limits.output_bytes){
        return Err("E_SCOPE: fresh composition and independent plain canvas only".into())
    }
    let held=modalities::media(a,row,b)?;
    if row.get("canvasEmission").is_some(){
        // The independent full-frame detail map must support at least one
        // nontrivial ordering of regions. Recompute it from the sealed raw
        // raster at execution; no target descriptors reach the producer.
        let cells=held["target"]["detail"]["cells"].as_array().filter(|list|list.len()==256)
            .ok_or("E_EVIDENCE: full contrast distribution")?;
        let mut regions=[0u64;16];
        for (i,cell) in cells.iter().enumerate(){
            let bin=i/64*4+i%16/4;
            for k in [3usize,4]{
                regions[bin]=regions[bin].checked_add(cell[k].as_u64().ok_or("E_EVIDENCE: reference gradient")?)
                    .ok_or("E_LIMIT: reference gradient mass")?;
            }
        }
        if regions.iter().filter(|v|**v>0).count()<2||regions.iter().all(|v|*v==regions[0]){
            return Err("E_EVIDENCE: composition needs uneven contrast across multiple regions".into())
        }
    }
    let projection=hash(operative::field(&held["target"],"rgba")?.as_bytes());
    if excluded.contains(&projection)||!reserved.insert(projection.clone()){return Err("E_EVIDENCE: repeated or exposed held projection".into())}
    keys.insert(format!("subject:{projection}"));
    modalities::visual(a,&row["canvas"],&held["target"],b)?;
    let study=study(a,row,b)?;
    for sha in [operative::field(row,"source")?,operative::field(row,"media")?,operative::field(&held["target"],"raw")?]{
        modalities::physical(sha)?;
        if excluded.contains(sha)||!reserved.insert(sha.to_owned()){return Err("E_EVIDENCE: repeated or exposed downstream reference".into())}
        keys.insert(format!("source:{sha}"));
    }
    for view in study["originals"].as_array().ok_or("E_INCOMPLETE: composition views")?{
        let projection=hash(operative::field(view,"rgba")?.as_bytes());
        if excluded.contains(&projection)||!reserved.insert(projection.clone()){return Err("E_EVIDENCE: repeated or exposed composition projection".into())}
        keys.insert(format!("subject:{projection}"));
    }
    for survey in study["surveys"].as_array().ok_or("E_INCOMPLETE: complete composition surveys")?{
        for name in ["sha256","coverageDigest"]{
            let digest=operative::field(survey,name)?;modalities::physical(digest)?;
            if excluded.contains(digest)||!reserved.insert(digest.to_owned()){return Err("E_EVIDENCE: repeated or exposed composition original".into())}
            keys.insert(format!("source:{digest}"));
        }
    }
    Ok(keys)
}

// A fresh, non-exported authority signs this one new K03. Never use the
// reviewer key to create a test input, or let the candidate choose a host
// path, key, alias, existing namespace, mutable Library pointer or grant.
fn issue(a:&Authority,id:&str,index:usize,owner:&Value,mut draft:Value,maximum:u64,b:&mut Budget<'_>,
         cancel:&Arc<AtomicBool>)->Result<Value>{
    modalities::physical(id)?;
    let namespace=operative::field(&draft,"namespace")?.to_owned();
    let result=operative::digest_metered("phone-composition-producer-result/1",&draft,&mut |n|b.charge(n,0))?;
    let mut secret=[0u8;32];getrandom::fill(&mut secret).map_err(|error|format!("E_ENTROPY: {error}"))?;
    let key=SigningKey::from_bytes(&secret);secret.fill(0);
    let public=key.verifying_key().to_bytes().iter().map(|v|format!("{v:02x}")).collect::<String>();
    let path=a.root.join(format!("composition-{id}-{index}.asterion"));
    let mut trust=json!({"trustedKeys":{}});trust["trustedKeys"][namespace.as_str()]=json!([public]);
    let mut request=json!({"trustedKeys":trust["trustedKeys"],"construct":true,"edit":true,
        "path":a.root.join(format!("never-published-{id}-{index}.asterion")),"stagingPath":path,
        "namespace":namespace,"profile":"K03","authorityEpoch":1,"maximumCandidateBytes":maximum,
        "budget":b.limits,"discovery":{"knowledgeProducer":{"namespace":owner["namespace"],"revision":owner["revision"],
            "sha256":owner["sha256"],"resultSha256":result}}});
    for chunk in draft["chunks"].as_array().ok_or("E_TYPE: emitted composition chunks")?{
        if !chunk["bytes"].is_array()||chunk.get("path").is_some()||chunk.get("sourcePack").is_some()||chunk.get("offset").is_some(){
            return Err("E_PERMISSION: private composition may emit bytes only".into())
        }
    }
    for key in ["records","exports","chunks","ownedRoots","evidenceRoots","dependencies"]{request[key]=draft[key].take();}
    drop(draft);
    let issued=native_construct::stage_candidate_owned_metered(&request,cancel,&key,b)?;
    drop(request);drop(key);
    if issued["state"]!="private_unpublished_candidate"||issued["candidateFile"]!=json!(path)||issued["published"]!=false||
        issued["closureVerified"]!=true||issued["nativeProfileValid"]!=true||issued["namespace"]!=namespace||
        issued["candidateBytes"].as_u64().is_none_or(|n|n==0||n>maximum){
        return Err("E_INTEGRITY: private composition issuance".into())
    }
    Ok(json!({"profile":"K03","namespace":namespace,"revision":issued["revision"],"sha256":issued["candidateSha256"],
        "bytes":issued["candidateBytes"],"manifestChunk":issued["manifestChunk"],"file":path,"trust":trust,
        "creatorResult":result,"creator":owner,"published":false}))
}

// Each comparison opens the same signed, self-contained E01, with identical
// operation, interpreter, seed, physical reference and independent limits.
// A slow call cannot borrow a later control's allowance.
fn consumer_pass(pin:&Value,rule:Option<&Value>,row:&Value,a:&Authority,id:&str,index:usize,b:&mut Budget<'_>,
                 flag:&Arc<AtomicBool>)->Result<Value>{
    let old=b.limits.clone();
    let mut limit=old.clone();
    macro_rules! bound{($field:ident)=>{
        limit.$field=b.$field.checked_add(old.$field/5).filter(|n|*n<=old.$field)
            .ok_or("E_RESOURCE_EXHAUSTED: identical downstream comparison ceilings")?;
    }}
    bound!(work);bound!(read_bytes);bound!(output_bytes);bound!(branches);
    b.limits=limit;
    let result=(||->Result<Value>{
        let session=opened(pin,b)?;
        let input=&row["consumer"];
        let resolver=operative::field(pin,"resolver")?;
        let interpreted=if resolver.is_empty(){
            session.phone_edition("E01","",b)?;
            json!({"brief":operative::field(input,"brief")?})
        }else{session.phone_interpret(operative::field(input,"utterance")?,"E01",resolver,b,flag.clone())?};
        if interpreted!=json!({"brief":input["brief"]}){return Err("E_INTERPRETATION: sealed consumer intent differs".into())}
        let mut page=modalities::media(a,row,b)?;
        let mut request=json!({"expected":pin["revision"],"namespace":pin["namespace"],"profile":"E01",
            "producerNamespace":pin["namespace"],"producerSha256":pin["sha256"],"seed":vec![0u8;32],
            "case":interpreted,"canvas":row["canvas"],"editionTarget":"progressive-creation"});
        request["target"]=page["target"].take();
        if let Some(emission)=row.get("canvasEmission"){
            request["canvasEmission"]=emission.clone();
            request["compositionMeasurement"]=json!(true);
        }
        if let Some(rule)=rule{request["visualKnowledge"]=json!([rule]);}
        let (reference,source)=modalities::visual(a,&request["canvas"],&request["target"],b)?;
        if source.is_some(){return Err("E_SCOPE: independent composition creation only".into())}
        let scratch=(None,modalities::scratch(a,id,index,3)?,modalities::scratch(a,id,index,4)?);
        let held=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?;
        let free=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: composition consumer request")?;
        let value=b.with_memory_cap(free,|b|session.phone_observe(&request,Some(reference),Some(scratch),b,flag.clone()))?;
        if value["revision"]!=pin["revision"]||value["canonicalWrite"]!=false||value["qualityAccepted"]!=false||
            (rule.is_some()&&value["jointProducerSha256"]!=pin["sha256"]){
            return Err("E_INTEGRITY: downstream producer not bound to observed operation".into())
        }
        Ok(value)
    })();
    b.limits=old;
    result
}

pub(super) fn observe(q:&Value,side:&str,resolved:&Value,row:&Value,a:&Authority,id:&str,index:usize,
                      b:&mut Budget<'_>,flag:Arc<AtomicBool>,retained:Option<&Value>)->Result<Value>{
    if resolved["argument"]!="K03"||q["edition"]["composition"]["issuePrivate"]!=true{
        return Err("E_PERMISSION: separate authorization for private signed study required".into())
    }
    let owner=json!({"namespace":q["target"]["namespace"],"revision":q["target"][side],"sha256":q["target"][format!("{side}Sha256")]});
    let proposals=if row.get("creatorProposals").is_some(){
        Some(observe_proposals(q,side,row,index,&owner,b,&flag)?)
    }else{None};
    let namespace=match retained{
        Some(pin)=>operative::field(pin,"namespace")?.to_owned(),
        None=>NamespaceId::mint()?.to_string()
    };
    let inputs=study(a,row,b)?;
    let held=crate::native_program::value_bytes(&inputs,b.limits.memory_bytes,0)?;
    let free=b.limits.memory_bytes.checked_sub(held).ok_or("E_RESOURCE_EXHAUSTED: held study source memory")?;
    let draft=b.with_memory_cap(free,|b|{
        let creator=open(q,side,b)?;
        creator.phone_compose(&owner,operative::field(resolved,"brief")?,&namespace,inputs,b,flag.clone())
    })?;
    let max=row["study"]["maximumBytes"].as_u64().ok_or("E_SCOPE: independent issuance storage grant")?;
    let issued=if let Some(pin)=retained{
        // The historical probe has no signing or issuance budget. Recompute
        // from the same study, then use the original operative file only if
        // the complete candidate still matches its signed producer receipt.
        let current=operative::digest_metered("phone-composition-producer-result/1",&draft,&mut |n|b.charge(n,0))?;
        drop(draft);
        if pin["creator"]!=owner||pin["creatorResult"]!=current{
            return Err("E_DRIFT: private study no longer produces the retained composition".into())
        }
        pin.clone()
    }else{issue(a,id,index,&owner,draft,max,b,&flag)?};
    let binding=&q["edition"]["composition"];
    let competing=&binding["competing"];let consumer=&binding["consumer"];
    let visual=modalities::instrument("E01",true)?;
    let absent=consumer_pass(consumer,None,row,a,id,index,b,&flag)?;
    let competitor={
        let rule=opened(competing,b)?.phone_composition_rule(competing,b,flag.clone())?;
        consumer_pass(consumer,Some(&rule),row,a,id,index,b,&flag)?
    };
    let (produced,operation)={
        let rule=opened(&issued,b)?.phone_composition_rule(&issued,b,flag.clone())?;
        let operation=operative::digest_metered("actual-k03-condition/1",&rule,&mut |n|b.charge(n,0))?;
        (consumer_pass(consumer,Some(&rule),row,a,id,index,b,&flag)?,operation)
    };
    let layout=row.get("canvasEmission").is_some();
    let mut errors=produced["errors"].clone();
    let loss=modalities::loss(&visual,&errors,row)?;
    let mut controls=json!({});
    for (key,result) in [("absent",absent),("competing",competitor)]{
        let cost=modalities::loss(&visual,&result["errors"],row)?;
        let protected=modalities::preserve(&visual,&result["errors"],&errors)?;
        let mut pass=protected&&loss<cost&&produced["outputDigest"]!=result["outputDigest"];
        controls[key]=json!({"loss":cost,"outputDigest":result["outputDigest"],"errors":result["errors"],"protected":protected});
        if layout{
            let gain=modalities::layout_gain(&result["errors"],&errors)?&&
                produced["progressiveExport"]["rgbaSha256"]!=result["progressiveExport"]["rgbaSha256"];
            controls[key]["layoutBetter"]=json!(gain);
            controls[key]["progressiveExport"]=result["progressiveExport"].clone();
            pass&=gain;
        }
        errors[format!("{key}Failure")]=json!(u8::from(!pass));
    }
    errors["downstreamLoss"]=json!(loss);
    let input=operative::digest_metered("phone-composition-consumer/1",&row["consumer"],&mut |n|b.charge(n,0))?;
    let mut receipt=json!({"issued":issued,"operation":operation,"consumer":consumer["sha256"],"interpreter":consumer["resolver"],
        "competing":competing["sha256"],"input":input,"output":produced["outputDigest"],"controls":controls,
        "published":false,"evaluatorOnly":true});
    if layout{receipt["progressiveExport"]=produced["progressiveExport"].clone();}
    if let Some(packet)=proposals{
        let resolver=q["edition"][dependencies(index,width(q))]["dependencies"].get("E07").and_then(Value::as_str).unwrap_or("");
        errors["creatorProposalFailures"]=json!(failures(row,&packet,resolver,b)?);
        receipt["creatorProposals"]=packet;
    }
    errors["fixedComparators"]=json!(fixed(&receipt,b)?);
    let digest=operative::digest_metered("phone-issued-composition/1",&receipt,&mut |n|b.charge(n,0))?;
    Ok(json!({"revision":owner["revision"],"outputDigest":digest,"downstream":receipt,
        "errors":errors,"canonicalWrite":false,"qualityAccepted":false}))
}

// Equal controls are a prerequisite, not evidence of gain. A changed
// comparison output or measurement invalidates the matched experiment,
// including both isolated cross arms. Never compare only producer labels.
fn fixed(receipt:&Value,b:&mut Budget<'_>)->Result<String>{
    let controls=&receipt["controls"];
    for role in ["absent","competing"]{
        modalities::physical(operative::field(&controls[role],"outputDigest")?)?;
    }
    operative::digest_metered("phone-k03-fixed-comparators/1",&json!([receipt["consumer"],receipt["interpreter"],receipt["input"],
        receipt["competing"],controls["absent"]["outputDigest"],controls["absent"]["errors"],
        controls["competing"]["outputDigest"],controls["competing"]["errors"]]),&mut |n|b.charge(n,0))
}

pub(super) fn verify(a:&Authority,id:&str,index:usize,observation:&Value,row:&Value,dependencies:&Value,b:&mut Budget<'_>)->Result<()>{
    let receipt=&observation["downstream"];
    if row.get("creatorProposals").is_some(){
        let count=failures(row,&receipt["creatorProposals"],dependencies.get("E07").and_then(Value::as_str).unwrap_or(""),b)?;
        if observation["errors"]["creatorProposalFailures"]!=count{return Err("E_INTEGRITY: changed Creator proposal verdict".into())}
    }else if receipt.get("creatorProposals").is_some()||observation["errors"].get("creatorProposalFailures").is_some(){
        return Err("E_SCOPE: unsolicited Creator proposal observation".into())
    }
    let issued=&receipt["issued"];
    let path=a.root.join(format!("composition-{id}-{index}.asterion"));
    if observation["errors"]["fixedComparators"]!=fixed(receipt,b)?||receipt["published"]!=false||receipt["evaluatorOnly"]!=true||issued["file"]!=json!(path)||
        !path.symlink_metadata()?.is_file()||issued["creator"]["revision"]!=observation["revision"]||
        operative::digest_metered("phone-issued-composition/1",receipt,&mut |n|b.charge(n,0))?!=operative::field(observation,"outputDigest")?{
        return Err("E_INTEGRITY: incorrect signed K03 delivery binding".into())
    }
    let mut file=File::open(path)?;
    let mut left=file.metadata()?.len();
    if left==0||issued["bytes"]!=left{return Err("E_INTEGRITY: issued K03 storage changed".into())}
    let mut digest=Sha256::new();let mut block=[0u8;32768];
    while left>0{
        let n=left.min(block.len()as u64);b.charge(8*n,n)?;
        file.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
    }
    if issued["sha256"]!=format!("{:x}",digest.finalize()){return Err("E_INTEGRITY: issued K03 changed".into())}
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn seven_companion_observations_are_sealed_separately_and_cannot_offset_an_error(){
        let flag=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&flag);
        let mut tasks=Vec::new();let mut proofs=Vec::new();
        for kind in KINDS{
            let input=json!({"brief":format!("independent {kind}"),"argument":kind});
            let mut case=input.clone();case["utterance"]=json!(format!("request {kind}"));
            tasks.push(json!({"case":case,"target":[{"path":["a"],"literal":"1"},{"path":["a"],"related":["b"],"operator":"less"}]}));
            proofs.push(json!({"kind":kind,"output":hash(kind.as_bytes()),
                "resolved":operative::digest("phone-interpreted-input",&input).unwrap(),
                "errors":{"unreachableNodes":0,"duplicateKeys":0,"missingPaths":0,"contradictedValues":0,"failedRelations":0}}));
        }
        let sample=json!({"creatorProposals":tasks});
        let mut receipt=json!({"resolver":"pinned","deliveries":proofs});
        assert!(proposals(std::slice::from_ref(&sample)).unwrap());
        assert!(proposals(&[sample.clone(),json!({})]).is_err());
        let mut shuffled=sample.clone();shuffled["creatorProposals"].as_array_mut().unwrap().swap(1,2);
        assert!(packet(&shuffled).is_err());
        let (source,input)=proposal_evidence(&sample,"task","reference").unwrap();
        let mut altered=sample.clone();altered["creatorProposals"][5]["target"][0]["literal"]=json!("2");
        let (new_source,new_input)=proposal_evidence(&altered,"task","reference").unwrap();
        assert_ne!(source,new_source);assert_eq!(input,new_input);
        assert_eq!(failures(&sample,&receipt,"pinned",&mut b).unwrap(),0);
        assert!(failures(&sample,&receipt,"moved",&mut b).is_err());
        receipt["deliveries"][4]["errors"]["failedRelations"]=json!(1);
        assert_eq!(failures(&sample,&receipt,"pinned",&mut b).unwrap(),1);
        receipt["deliveries"][3]["errors"]["missingPaths"]=Value::Null;
        assert!(failures(&sample,&receipt,"pinned",&mut b).is_err());
        altered["creatorProposals"][5]["target"][0]["path"]=json!(["derivative"]);
        assert!(assertions(&altered["creatorProposals"][5]).is_err());
    }
    #[test]
    fn changed_rival_or_interpreter_invalidates_the_match_but_producer_gain_is_not_a_control(){
        let flag=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:10_000_000,read_bytes:10_000_000,output_bytes:10_000_000,memory_bytes:10_000_000,
            depth:64,branches:10000},&flag);
        let mut record=json!({"consumer":"c","interpreter":"i","competing":"k","input":"task","output":"old",
            "controls":{"absent":{"outputDigest":"a".repeat(64),"errors":{"a":3}},
                        "competing":{"outputDigest":"b".repeat(64),"errors":{"b":4},"protected":false}}});
        let signature=fixed(&record,&mut b).unwrap();
        record["output"]=json!("improved");
        record["controls"]["competing"]["protected"]=json!(true);
        assert_eq!(signature,fixed(&record,&mut b).unwrap());
        record["controls"]["competing"]["errors"]["b"]=json!(2);
        assert_ne!(signature,fixed(&record,&mut b).unwrap());
        record["controls"]["competing"]["errors"]["b"]=json!(4);
        record["interpreter"]=json!("other");
        assert_ne!(signature,fixed(&record,&mut b).unwrap());
        record["controls"]["absent"]["outputDigest"]=Value::Null;
        assert!(fixed(&record,&mut b).is_err());
    }
}
