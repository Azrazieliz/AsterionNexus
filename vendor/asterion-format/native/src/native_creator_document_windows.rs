//! Independent local learned construction for one long actual unfamiliar text.
//! The window is never an independent original or a separately acquired fact.
//! All bytes and exact learned observations remain in the full grounding input.
use super::*;
use sha2::{Digest,Sha256};

fn sha(text:&str)->String{format!("{:x}",Sha256::digest(text.as_bytes()))}
struct Source<'a>{row:&'a Value,raw:&'a str,root:&'a str,windows:&'a Vec<Value>}
fn source<'a>(context:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Source<'a>>>{
    let Some(row)=context["task"]["evidence"].as_array().filter(|a|a.len()==1).and_then(|a|a.first())else{return Ok(None)};
    let Some(root)=row["root"].as_str()else{return Ok(None)};
    let native=&row["native"];
    let report=&native["learnedInterpretation"];
    if report["schema"]!="nexus.creator-acquired-observation/1"||report["sourceSha256"]!=root||report["modality"]!="text"||
        report["independentlyAccepted"]!=false||report["claimsCanonicalTruth"]!=false||report["allBytesInterpreted"]!=true{return Ok(None)}
    let Some(windows)=report["windows"].as_array()else{return Ok(None)};
    let mut texts=native["observations"].as_array().into_iter().flatten().filter_map(|o|o["selection"]["text"].as_str());
    let Some(raw)=texts.next()else{return Ok(None)};
    b.charge(raw.len()as u64/8+1,c)?;
    if texts.next().is_some()||row["bytes"]!=raw.len()||row["sha256"]!=root||sha(raw)!=root{return Ok(None)}
    if report["sourceBytes"]!=raw.len()||report["completedBytes"]!=raw.len(){return Ok(None)}
    Ok(Some(Source{row,raw,root,windows}))
}
fn span(row:&Value,raw:&str)->Option<(usize,usize)>{
    let a=usize::try_from(row["scope"]["startByte"].as_u64()?).ok()?;
    let z=usize::try_from(row["scope"]["endByte"].as_u64()?).ok()?;
    raw.get(a..z).filter(|s|!s.is_empty())?;Some((a,z))
}
fn complete(row:&Value)->bool{
    row["operation"]=="interpret/text"&&row["complete"]==true&&row["outputSha256"].as_str().is_some_and(|s|s.len()==64)&&
    row["alternatives"].as_array().is_some_and(|a|!a.is_empty()&&a.iter().all(|r|r["searchComplete"]==true&&r["independentlyAccepted"]==false))
}
fn primary(s:&Source,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<(usize,usize,usize)>>>{
    let mut out=Vec::new();let mut at=0;
    for(i,w)in s.windows.iter().enumerate(){b.charge(1,c)?;
        if w["scope"]["windowKind"]!="primary"{continue}
        let Some((a,z))=span(w,s.raw)else{return Ok(None)};
        if a!=at||!complete(w){return Ok(None)}at=z;out.push((i,a,z));
    }
    Ok((out.len()>1&&at==s.raw.len()).then_some(out))
}
fn receipt(s:&Source,i:usize,a:usize,z:usize)->Value{
    json!({"schema":"asterion.creator-document-window/1","sourceRoot":s.root,"originalByteSpan":[a,z],
        "originalWindowIndex":i,"literalSha256":sha(&s.raw[a..z]),"acquiredOutputSha256":s.windows[i]["outputSha256"],
        "sourceBytes":s.raw.len(),"independentOriginal":false})
}
pub(super) fn partition_document(context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(s)=source(context,b,c)?else{return partition_relational(context,tokenizer,trained,b,c)};
    let Some(spans)=primary(&s,b,c)?else{return partition_relational(context,tokenizer,trained,b,c)};
    let full=token_count(context,tokenizer,b,c)?;
    if full<=trained{return partition_relational(context,tokenizer,trained,b,c)}
    let mut groups=Vec::new();let mut maximum=0;
    let mut bridges=BTreeMap::<u64,Vec<usize>>::new();
    for (i,w) in s.windows.iter().enumerate(){
        b.charge(1,c)?;
        if w["scope"]["windowKind"]=="boundary-bridge"&&span(w,s.raw).is_some(){
            if let Some(k)=w["scope"]["crossesByteBoundary"].as_u64(){bridges.entry(k).or_default().push(i);}
        }
    }
    let graph=&s.row["native"]["semanticRelations"]["textual"];
    let mut role_index=BTreeMap::<&str,Vec<&Value>>::new();
    let mut joint_index=BTreeMap::<&str,Vec<&Value>>::new();
    for(row,key)in [( &graph["localAcquiredRoleGraphs"],&mut role_index),(&graph["jointSourceIncidence"],&mut joint_index)]{
        for item in row.as_array().into_iter().flatten(){b.charge(1,c)?;if let Some(id)=item["window"].as_str(){key.entry(id).or_default().push(item);}}
    }
    let mut base=context.as_object().ok_or("E_TYPE: Creator document context")?.iter().filter(|(k,_)|k.as_str()!="task").map(|(k,v)|(k.clone(),v.clone())).collect::<serde_json::Map<_,_>>();
    let mut task=context["task"].as_object().ok_or("E_TYPE: Creator document task")?.iter().filter(|(k,_)|k.as_str()!="evidence").map(|(k,v)|(k.clone(),v.clone())).collect::<serde_json::Map<_,_>>();
    task.insert("evidence".into(),json!([]));base.insert("task".into(),Value::Object(task));let base=Value::Object(base);
    let mut scalar_at=0usize;
    for(i,a,z)in spans{
        let literal=&s.raw[a..z];let next_scalar=scalar_at.checked_add(literal.chars().count()).ok_or("E_LIMIT: Creator document scalar offset")?;
        let proof=receipt(&s,i,a,z);
        // Keep the actual primary interpretation and both adjacent bridge
        // observations (including alternatives), all addressed by original
        // report indices. A bridge is context, not an independent source.
        let mut local=Vec::new();let mut indices=BTreeSet::new();
        let mut selected=BTreeSet::from([i]);
        selected.extend(bridges.get(&(a as u64)).into_iter().flatten().copied());
        selected.extend(bridges.get(&(z as u64)).into_iter().flatten().copied());
        for j in selected{
            b.charge(1,c)?;
            let w=&s.windows[j];let (x,y)=span(w,s.raw).unwrap();indices.insert(format!("w/{j}"));
            local.push(json!({"originalWindowIndex":j,"actualObservation":w,"originalLiteral":&s.raw[x..y],"originalByteSpan":[x,y]}));
        }
        let roles=indices.iter().flat_map(|id|role_index.get(id.as_str()).into_iter().flatten().copied()).collect::<Vec<_>>();
        let joint=indices.iter().flat_map(|id|joint_index.get(id.as_str()).into_iter().flatten().copied()).collect::<Vec<_>>();
        let mut row=Value::Object(s.row.as_object().ok_or("E_TYPE: exact document row")?.iter().filter(|(k,_)|k.as_str()!="native").map(|(k,v)|(k.clone(),v.clone())).collect());
        // Only local projections may be interpreted as local. Keep original
        // root/extent as provenance, never claim the slice hashes to the root.
        row["native"]=json!({"claimsCanonicalTruth":false,"sourceWindow":proof,"observations":[{"selection":{
            "start":scalar_at,"end":next_scalar,"units":"Unicode scalar positions","text":literal,"completeOriginal":false}}],
            "acquiredWindowObservations":local,"semanticRelations":{"textual":{"localAcquiredRoleGraphs":roles,"jointSourceIncidence":joint,
                "allSourceBytesObserved":false,"semanticEntailmentEstablished":false}}});
        scalar_at=next_scalar;
        let patch=json!({"evidence":[row],"documentConstructionScope":{"schema":"asterion.creator-document-window/1","sourceWindow":proof,
            "mode":"local-contribution-to-complete-owner-objective","completeOriginalRetainedForGrounding":true,
            "sourceRole":"same-original-not-new-source"}});
        let actual=b.with_live_scope(|b|{let mut candidate=base.clone();for(k,v)in patch.as_object().unwrap(){candidate["task"][k]=v.clone();}
            token_count(&candidate,tokenizer,b,c)})?;
        maximum=maximum.max(actual);
        let size=crate::native_program::value_bytes(&patch,b.max_bytes,0)?;
        b.reserve(size.checked_add(1024).ok_or("E_LIMIT: retained Creator document projection")?)?;
        groups.push(json!({"roots":[s.root],"taskPatch":patch,"partitionReceipt":proof,"actualContextTokenCount":actual}));
    }
    // If shared objective and derived context swamp every local slice, retain
    // the existing complete decoder; no unusable redundant invocations.
    if maximum>=full{return partition_relational(context,tokenizer,trained,b,c)}
    Ok(json!({"groups":groups,"sourceRoots":[s.root],"partitioned":true,"fullTokenCount":full,"maximumLocalTokenCount":maximum,
        "trainedContextSlots":trained,"sameOriginalWindowPartition":true,"completeOriginalRetained":true}))
}

/// Rebase exact byte spans of an actual local learned written policy. The
/// original must be literally identical to its window. A rule referring to
/// a different synthetic source is not silently repaired.
fn rebase(material:&mut Value,raw:&str,a:usize,z:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if material["derivative"]!="K02"{return Ok(true)}
    let Some(policy)=material.pointer_mut(WRITTEN_POLICY)else{return Ok(true)};
    let Some(local)=policy["source"].as_str()else{return Ok(false)};
    let start=if local==raw{0}else if local==&raw[a..z]{a}else{return Ok(false)};
    let extent=local.len();
    let Some(rules)=policy["rules"].as_array_mut()else{return Ok(false)};
    for rule in rules{
        b.charge(1,c)?;
        let offset=|k:&str|rule["span"][k].as_u64().and_then(|n|usize::try_from(n).ok());
        let(Some(x),Some(y))=(offset("startByte"),offset("endByte"))else{return Ok(false)};
        if x>=y||y>extent{return Ok(false)}
        let(Some(x),Some(y))=(start.checked_add(x),start.checked_add(y))else{return Ok(false)};
        if raw.get(x..y).is_none_or(|s|s.trim().is_empty())||x<a||y>z{return Ok(false)}
        rule["span"]=json!({"startByte":x,"endByte":y});
    }
    b.reserve(raw.len()as u64)?;
    policy["source"]=json!(raw);Ok(true)
}

pub(super) fn compose_document(fragments:&Value,expected:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let s=source(context,b,c)?.ok_or("E_INTEGRITY: Creator document original")?;
    let spans=primary(&s,b,c)?.ok_or("E_INTEGRITY: Creator document coverage")?;
    let parts=rows(fragments)?;
    if expected!=&json!([s.root])||parts.len()!=spans.len(){return Err("E_INTEGRITY: complete same-original partition roster".into())}
    let mut materials=Vec::new();let mut proofs=Vec::new();
    for(part,(i,a,z))in parts.iter().zip(spans){
        b.charge(1,c)?;
        let proof=receipt(&s,i,a,z);
        if part["roots"]!=json!([s.root])||part["partitionReceipt"]!=proof{return Err("E_INTEGRITY: Creator document span receipt".into())}
        let decoded=&part["decoded"];
        let Some(values)=decoded["values"].as_array().filter(|r|decoded["complete"]==true&&r.len()==1)else{
            return Ok(miss("unresolved-document-window-frontier",json!({"sourceWindow":proof,"actualLocalFrontier":decoded})))
        };
        let tree=&values[0]["value"];
        let mut value=match creator_tree::materialize_proposal(tree){Ok(v)=>v,Err(_)=>return Ok(miss("invalid-document-window-proposal",proof))};
        let domain=match value["derivative"].as_str(){Some("K01")=>"character",Some("K02")=>"methodology",Some("K03")=>"theme",Some("K04")=>"style",Some("K05")=>"artist",Some("K06")=>"motion",_=>return Ok(miss("unsupported-document-window-derivative",proof))};
        if !value["data"][domain].is_object(){return Ok(miss("invalid-document-window-derivative",proof))}
        if !rebase(&mut value,s.raw,a,z,b,c)?{
            return Ok(miss("unresolved-document-window-policy-anchor",json!({"sourceWindow":proof,"actualLocalProposal":value})))
        }
        let extent=crate::native_program::value_bytes(&value,b.max_bytes,0)?;b.reserve(extent.checked_add(512).ok_or("E_LIMIT: Creator local document proposal")?)?;
        proofs.push(json!({"sourceWindow":proof,"typedProposalDigest":crate::operative::digest_metered("creator-source-fragment/1",tree,&mut|n|b.charge(n,c))?,
            "decodePolicy":decoded["decode_policy"]}));
        materials.push(value);
    }
    let mut result=materials[0].clone();
    let mut merger=Merge{origins:BTreeMap::from([(String::new(),0)]),current:0,b,c};
    for(i,material)in materials.iter().enumerate().skip(1){
        merger.current=i;
        if let Some(conflict)=merger.merge(&mut result,material.clone(),"",0,false)?{
            let origins=proofs.iter().map(|p|vec![p["sourceWindow"]["sourceRoot"].clone()]).collect::<Vec<_>>();
            let reconciliation=inventory(&materials,&origins,merger.b,merger.c)?;
            let mut unresolved=miss("conflicting-same-original-window-content",json!({"path":conflict.path,"leftWindow":proofs[conflict.left],"rightWindow":proofs[conflict.right]}));
            unresolved["bounded_search"]["composition"]["reconciliation"]=reconciliation;
            unresolved["bounded_search"]["composition"]["documentWindowReceipts"]=json!(proofs);
            return Ok(unresolved);
        }
    }
    if result["derivative"]=="K02"&&result.pointer(WRITTEN_POLICY).is_some(){
        let mut fault=false;
        if let Err(e)=written_rules::evaluate(result.pointer(WRITTEN_POLICY).unwrap(),&Value::Null,&Value::Null,|n|{let r=b.charge(n,c);fault|=r.is_err();r}){
            if fault||e.to_string().starts_with("E_RESOURCE"){return Err(e)}
            return Ok(miss("invalid-composed-document-policy",json!({"documentWindowReceipts":proofs})))
        }
    }
    let size=crate::native_program::value_bytes(&result,b.max_bytes,0)?;
    b.reserve(size.checked_mul(6).ok_or("E_LIMIT: composed document typed proposal")?)?;
    let tree=creator_tree::type_proposal(&result)?;
    let composition=json!({"state":"exactly-composed-document-windows","sourceRoots":[s.root],"fragmentReceipts":proofs,
        "sameOriginal":true,"completeOriginalByteCoverage":true,"writtenRuleSpansRebasedToOriginal":result["derivative"]=="K02",
        "independentlyAccepted":false,"canonicalWrite":false});
    Ok(json!({"complete":true,"values":[{"value":tree,"composition":composition}],
        "decode_policy":"same-original-window-composition/1","bounded_search":{"composition":composition}}))
}
