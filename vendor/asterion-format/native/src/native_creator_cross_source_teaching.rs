//! Reopen exact cross-original source support for a *scoped* learned
//! compact reconciliation. The model saw the compact evidence context;
//! source verification reuses only the original observed rows needed for
//! its actual supported witness. No merged tree is a teaching target.
use crate::{owned_inference::Budget,owned_decode::creator_tree,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::{AtomicBool,Ordering}};
fn digest(domain:&str,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{crate::operative::digest_metered(domain,v,&mut|n|b.charge(n,c))}
fn keep(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{let n=crate::native_program::value_bytes(v,b.max_bytes,0)?;b.reserve(n.checked_add(256).ok_or("E_LIMIT: scoped cross-source reopening")?)?;b.charge(n.div_ceil(8)+1,c)}
fn esc(v:&str)->String{v.replace('~',"~0").replace('/',"~1")}
fn child(p:&str,k:&str)->String{format!("{p}/{}",esc(k))}
fn fields(p:&str)->Option<Vec<String>>{Some(p.strip_prefix('/')?.split('/').map(|v|v.replace("~1","/").replace("~0","~")).collect())}
fn keyed(v:&Value)->Option<&str>{v.get("key").or_else(||v.get("id"))?.as_str()}
fn records(p:&str)->bool{matches!(p,"/objects"|"/relations"|"/assertions"|"/mechanisms"|"/data/methodology/writtenPolicy/rules")}
// Convert keyed paths from the exact composition dispute inventory to
// numeric JSON pointers without guessing a record's local position.
fn disputed_pointer(candidate:&Value,logical:&str)->Option<String>{
    let mut at=candidate;let mut path=String::new();
    for key in fields(logical)?{
        if records(&path)&&at.is_array(){
            let mut rows=at.as_array()?.iter().enumerate().filter(|(_,v)|keyed(v)==Some(key.as_str()));
            let(i,row)=rows.next()?;if rows.next().is_some(){return None}at=row;path=child(&path,&i.to_string());
        }else if at.is_array(){let i=key.parse::<usize>().ok()?;at=at.get(i)?;path=child(&path,&key);}
        else{at=at.get(&key)?;path=child(&path,&key);}
    }
    Some(path)
}
// Moving a keyed root record during composition changes its numeric
// pointer, not its stable key or source witness.
fn raw_pointer(final_value:&Value,raw:&Value,final_path:&str)->Option<String>{
    let(mut final_at,mut raw_at)=(final_value,raw);let(mut final_prefix,mut raw_prefix)=(String::new(),String::new());
    for key in fields(final_path)?{
        if records(&final_prefix)&&final_at.is_array(){
            let row=final_at.get(key.parse::<usize>().ok()?)?;let id=keyed(row)?;
            let mut hits=raw_at.as_array()?.iter().enumerate().filter(|(_,v)|keyed(v)==Some(id));
            let(i,candidate)=hits.next()?;if hits.next().is_some(){return None}
            final_at=row;raw_at=candidate;final_prefix=child(&final_prefix,&key);raw_prefix=child(&raw_prefix,&i.to_string());
        }else if final_at.is_array(){
            let i=key.parse::<usize>().ok()?;final_at=final_at.get(i)?;raw_at=raw_at.get(i)?;
            final_prefix=child(&final_prefix,&key);raw_prefix=child(&raw_prefix,&key);
        }else{
            final_at=final_at.get(&key)?;raw_at=raw_at.get(&key)?;final_prefix=child(&final_prefix,&key);raw_prefix=child(&raw_prefix,&key);
        }
    }
    Some(raw_prefix)
}
fn within(path:&str,parent:&str)->bool{path==parent||path.strip_prefix(parent).is_some_and(|s|s.starts_with('/'))}
fn association(v:&Value)->&str{v["observations"][0]["association"].as_str().unwrap_or("")}
fn same_claim(a:&Value,z:&Value)->bool{
    ["path","sourceRoot","left","right","metric","predicate"].iter().all(|k|a[*k]==z[*k])&&association(a)==association(z)
}
fn exact_claim_fields(claim:&Value)->Vec<String>{
    let Some(p)=claim["path"].as_str()else{return vec![]};
    let mut names=Vec::new();
    match association(claim){
        "exact-acquired-cross-original-representation"=>{
            names.extend(["basis","literal"].into_iter().map(|k|child(p,k)));
            for side in ["leftRecord","rightRecord"]{for k in ["sourceRoot","recordIndex","anchorField"]{names.push(child(&child(p,side),k));}}
        },
        "exact-acquired-cross-modal-projection-representation"=>{
            names.extend(["basis","textSourceRoot","textRecordIndex","imageSourceRoot","comparison"].into_iter().map(|k|child(p,k)));
        },
        _=>{}
    }names
}
// Verify that the acquired compact model context really contained both
// exact original record addresses/comparison, not just similar labels.
fn linked(claim:&Value,compact:&Value)->Option<[String;2]>{
    let detail=&claim["observations"][0];
    if association(claim)=="exact-acquired-cross-original-representation"{
        let a=&detail["leftScope"];let z=&detail["rightScope"];
        let (ra,rz)=(a["sourceRoot"].as_str()?,z["sourceRoot"].as_str()?);
        if ra==rz{return None}
        let found=compact["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"].as_array()?.iter().any(|bridge|{
            if bridge["literal"]!=detail["requestedLiteral"]{return false}
            let matched=|root:&str,scope:&Value|bridge["originals"][root].as_array().is_some_and(|v|v.iter().any(|r|
                r["sourceRoot"]==root&&r["recordIndex"]==scope["recordIndex"]&&r["anchorField"]==scope["anchorField"]));
            matched(ra,a)&&matched(rz,z)
        });
        found.then(||[ra.to_owned(),rz.to_owned()])
    }else if association(claim)=="exact-acquired-cross-modal-projection-representation"{
        let ra=claim["sourceRoot"].as_str()?;let rz=claim["right"].as_str()?;
        let idx=claim["left"].as_str()?.strip_prefix("text-record/")?.parse::<u64>().ok()?;
        if ra==rz{return None}
        let found=compact["task"]["multimodalSpatialHypotheses"]["relations"].as_array()?.iter().any(|relation|
            relation["textSourceRoot"]==ra&&relation["textRecordIndex"]==idx&&relation["imageComparisons"].as_array().is_some_and(|v|
                v.iter().any(|r|r["imageSourceRoot"]==rz&&r["comparison"]==detail["requestedComparison"])));
        found.then(||[ra.to_owned(),rz.to_owned()])
    }else{None}
}
fn pin_matches(original:&Value,pin:&Value)->bool{
    ["root","sha256","mime","bytes","groups","provenance","rightsReceipt"].iter().all(|k|original[*k]==pin[*k])&&
        original["root"].is_string()&&original["root"]==original["sha256"]&&pin["native"]["projectionOnly"]==true
}
fn native_claims(material:&Value,reopen:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    crate::native_program::creator_grounding::reopen_cross_source_claims(material,reopen,b,c)
}
fn acquire_inner(row:&Value,final_value:&Value,context:&Value,report:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let teaching=&row["compactCrossSourceTeaching"];let composition=&row["composition"];
    if composition["state"]!="compact-cross-source-learned-recovery"||composition["coherentSourceContentPreserved"]!=true||
        composition["fullOriginalGroundingRequired"]!=true||composition["allDisputedGroupsCovered"]!=true{return Ok(None)}
    let compact=&teaching["context"];let tree=&teaching["tree"];
    if digest("creator-cross-view-context/1",compact,b,c)?!=composition["actualLearnedContextDigest"]{return Ok(None)}
    let raw=creator_tree::materialize_proposal(tree)?;
    let disputed=composition["resolvedDisputedPaths"].as_array().into_iter().flatten().filter_map(Value::as_str)
        .filter_map(|p|disputed_pointer(final_value,p)).collect::<Vec<_>>();
    if disputed.is_empty(){return Ok(None)}
    let mut confirmed=serde_json::Map::new();let mut final_paths=serde_json::Map::new();
    let mut selected=Vec::new();let mut roots=BTreeSet::new();
    for claim in report["claims"].as_array().into_iter().flatten(){
        b.charge(1,c)?;if claim["state"]!="supported"{continue}
        let Some(pair)=linked(claim,compact)else{continue};
        let Some(final_claim)=claim["path"].as_str()else{continue};
        let Some(raw_claim)=raw_pointer(final_value,&raw,final_claim)else{continue};
        let fields=exact_claim_fields(claim);
        // A repaired value cannot transfer credit if the same raw model
        // changed any *other* independently measured witness address.
        if fields.is_empty()||fields.iter().any(|p|raw_pointer(final_value,&raw,p).is_none_or(|r|raw.pointer(&r)!=final_value.pointer(p))){continue}
        let mut scope=Vec::new();
        for p in fields{
            if !disputed.iter().any(|d|within(&p,d)){continue}
            let Some(r)=raw_pointer(final_value,&raw,&p)else{continue};
            let Some(value)=final_value.pointer(&p)else{continue};
            if raw.pointer(&r)!=Some(value){continue}
            confirmed.insert(r.clone(),value.clone());final_paths.insert(r.clone(),json!(p));scope.push(r);
        }
        if !scope.is_empty(){
            let mut actual=claim.clone();actual["path"]=json!(raw_claim);
            selected.push(json!({"finalClaim":claim,"rawClaimAddress":actual,"confirmedPaths":scope,"originalRoots":pair}));
            roots.extend(pair);
        }
    }
    if selected.is_empty(){return Ok(None)}
    // Store each exact observed original once. Derived semantic caches
    // are deliberately removed because native admission re-derives them.
    let mut originals=Vec::new();let mut digests=serde_json::Map::new();
    for root in roots{
        let mut rows=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root);
        let Some(original)=rows.next()else{return Ok(None)};if rows.next().is_some(){return Ok(None)}
        let mut pins=compact["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root);
        let Some(pin)=pins.next()else{return Ok(None)};
        if pins.next().is_some()||!pin_matches(original,pin){return Ok(None)}
        keep(original,b,c)?;
        let mut retained=original.clone();if let Some(fields)=retained["native"].as_object_mut(){fields.remove("semanticRelations");}
        digests.insert(root.clone(),json!(digest("creator-cross-source-exact-original-observation/1",&retained,b,c)?));
        originals.push(retained);
    }
    let proof=json!({"schema":"asterion.creator-scoped-cross-source-reopening/1","rawTreeDigest":digest("creator-cross-source-actual-raw-tree/1",tree,b,c)?,
        "compactContextDigest":composition["actualLearnedContextDigest"],"exactDisputedPaths":composition["resolvedDisputedPaths"],"disputedFinalPointers":disputed,
        "sourceClaims":selected,"confirmed":confirmed,"finalPaths":final_paths,"originalRows":originals,"originalRowDigests":digests,
        "coherentSourceContentPreserved":true,"canonicalTruth":false,"independentlyAccepted":false});
    keep(&proof,b,c)?;Ok(Some(proof))
}
pub(crate) fn acquire(row:&Value,final_value:&Value,context:&Value,report:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let result=b.with_live_scope(|b|acquire_inner(row,final_value,context,report,b,c));
    match result{
        Ok(Some(v))=>{let n=crate::native_program::value_bytes(&v,b.max_bytes,0)?;
            if b.reserve(n.checked_add(256).ok_or("E_LIMIT: retained scoped cross-source proof")?).is_ok(){Ok(Some(v))}else{Ok(None)}},
        Ok(None)=>Ok(None),
        Err(e)if !c.load(Ordering::Relaxed)&&["E_LIMIT","E_RESOURCE","E_BUDGET"].iter().any(|p|e.to_string().starts_with(p))=>Ok(None),
        Err(e)=>Err(e)
    }
}
pub(crate) fn verify(tree:&Value,compact:&Value,proof:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<String>>{
    if proof["schema"]!="asterion.creator-scoped-cross-source-reopening/1"||proof["canonicalTruth"]!=false||
        proof["independentlyAccepted"]!=false||proof["coherentSourceContentPreserved"]!=true||
        proof["rawTreeDigest"]!=digest("creator-cross-source-actual-raw-tree/1",tree,b,c)?||
        proof["compactContextDigest"]!=digest("creator-cross-view-context/1",compact,b,c)?{
        return Err("E_EVIDENCE: actual compact Creator repair identity".into())
    }
    let raw=creator_tree::materialize_proposal(tree)?;
    let originals=proof["originalRows"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual cross-source reopen originals")?;
    let mut roots=BTreeSet::new();
    for original in originals{
        let root=original["root"].as_str().ok_or("E_EVIDENCE: exact cross-source root")?;
        let mut pins=compact["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root);
        let pin=pins.next().ok_or("E_EVIDENCE: actual compact source pin")?;
        if pins.next().is_some()||!roots.insert(root)||!pin_matches(original,pin)||
            proof["originalRowDigests"][root]!=digest("creator-cross-source-exact-original-observation/1",original,b,c)?{
            return Err("E_EVIDENCE: original source observation projection differs".into())
        }
    }
    let mut reopen=json!({"task":{"evidence":originals}});
    for k in ["crossOriginalRelationHypotheses","multimodalSpatialHypotheses"]{
        if let Some(graph)=compact["task"].get(k){reopen["task"][k]=json!({"schema":graph["schema"]});}
    }
    keep(&reopen,b,c)?;
    let actual=native_claims(&raw,&reopen,b,c)?;
    let values=proof["confirmed"].as_object().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact confirmed cross-source fields")?;
    let mut allowed=BTreeSet::new();let mut used_roots=BTreeSet::new();
    for selected in proof["sourceClaims"].as_array().into_iter().flatten(){
        let claim=&selected["rawClaimAddress"];
        let final_claim=&selected["finalClaim"];
        let pair=linked(final_claim,compact).ok_or("E_EVIDENCE: source relationship absent from actual acquired compact context")?;
        if selected["originalRoots"]!=json!(pair)||pair.iter().any(|r|!roots.contains(r.as_str()))||
            !actual.iter().any(|r|r["state"]=="supported"&&same_claim(r,claim)){
            return Err("E_EVIDENCE: exact cross-source learned claim no longer supported".into())
        }
        // Raw and final claim scope differ only by stable keyed addressing.
        let mut rebased=final_claim.clone();rebased["path"]=claim["path"].clone();
        if !same_claim(&rebased,claim){return Err("E_EVIDENCE: cross-source claim scope changed".into())}
        let eligible=exact_claim_fields(claim).into_iter().collect::<BTreeSet<_>>();
        for path in selected["confirmedPaths"].as_array().into_iter().flatten().filter_map(Value::as_str){
            if !eligible.contains(path)||raw.pointer(path)!=values.get(path){
                return Err("E_EVIDENCE: unverified cross-source replacement token path".into())
            }
            let final_path=proof["finalPaths"][path].as_str().ok_or("E_EVIDENCE: retained exact final path")?;
            // A logical keyed disputed path can differ from numeric final
            // path. Receipt includes the final/source-specific mapping;
            // the host independently matches exact signed final proposal.
            if !exact_claim_fields(final_claim).iter().any(|p|p==final_path)||
                path.strip_prefix(claim["path"].as_str().unwrap_or(""))!=final_path.strip_prefix(final_claim["path"].as_str().unwrap_or(""))||
                !proof["disputedFinalPointers"].as_array().into_iter().flatten().filter_map(Value::as_str).any(|p|within(final_path,p)){
                return Err("E_EVIDENCE: scoped final claim field mismatch".into())
            }
            allowed.insert(path.to_owned());
        }
        used_roots.extend(pair);
    }
    if allowed!=values.keys().cloned().collect::<BTreeSet<_>>()||used_roots!=roots.into_iter().map(str::to_owned).collect(){
        return Err("E_EVIDENCE: incomplete exact cross-source masked witnesses".into())
    }
    Ok(allowed)
}
