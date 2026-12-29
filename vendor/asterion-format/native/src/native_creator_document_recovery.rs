//! Compact exact original-window adjudication. Actual local acquired
//! observations stay intact; the decoder sees all windows owning a dispute
//! and the adjacent original bridges, not several invented "sources".
use super::*;
use super::{document_windows as d,cross_source_recovery as common};

fn plan_inner(original:&Value,ctx:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let attempt=&original["bounded_search"]["composition"];
    let inventory=&attempt["reconciliation"];
    if original["complete"]==true||attempt["reason"]!="conflicting-same-original-window-content"
        ||inventory["schema"]!="asterion.creator-composition-reconciliation/1"
        ||inventory["canonicalTruth"]!=false||inventory["independentlyAccepted"]!=false{return Ok(Value::Null)}
    let Some(source)=d::source(ctx,b,c)?else{return Ok(Value::Null)};
    let Some(primaries)=d::primary(&source,b,c)?else{return Ok(Value::Null)};
    let Some(receipts)=attempt["documentWindowReceipts"].as_array().filter(|v|v.len()==primaries.len())else{return Ok(Value::Null)};
    let mut exact=BTreeMap::new();
    for ((i,a,z),r)in primaries.iter().copied().zip(receipts){
        b.charge(1,c)?;
        let proof=d::receipt(&source,i,a,z);
        if r["sourceWindow"]!=proof||r["typedProposalDigest"].as_str().is_none_or(|s|s.len()!=64){return Ok(Value::Null)}
        exact.insert(i,(a,z,proof));
    }
    let Some(groups)=inventory["sourceGroups"].as_array().filter(|v|v.len()==exact.len())else{return Ok(Value::Null)};
    if !groups.iter().all(|v|v==&json!([source.root])){return Ok(Value::Null)}
    let Some(conflicts)=inventory["conflicts"].as_array().filter(|v|!v.is_empty())else{return Ok(Value::Null)};
    let mut involved=BTreeSet::<usize>::new();
    for conflict in conflicts{
        let Some(alts)=conflict["alternatives"].as_array().filter(|v|v.len()>1)else{return Ok(Value::Null)};
        for alt in alts{
            if alt["valueDigest"]!=common::digest("creator-composition-alternative/1",&alt["value"],b,c)?{return Ok(Value::Null)}
            let Some(ids)=alt["sourceWindowIndices"].as_array().filter(|v|!v.is_empty())else{return Ok(Value::Null)};
            for id in ids{
                b.charge(1,c)?;
                let Some(i)=id.as_u64().and_then(|n|usize::try_from(n).ok()).filter(|i|exact.contains_key(i))else{return Ok(Value::Null)};
                involved.insert(i);
            }
        }
    }
    if involved.len()<2{return Ok(Value::Null)}
    let boundaries=involved.iter().flat_map(|i|[exact[i].0,exact[i].1]).collect::<BTreeSet<_>>();
    let mut local=Vec::new();let mut indices=BTreeSet::new();
    let mut scopes=Vec::new();
    for (i,w) in source.windows.iter().enumerate(){
        b.charge(1,c)?;
        let Some((a,z))=d::span(w,source.raw).filter(|_|d::complete(w))else{continue};
        if !involved.contains(&i){
            if w["scope"]["windowKind"]!="boundary-bridge"{continue}
            let Some(k)=w["scope"]["crossesByteBoundary"].as_u64().and_then(|v|usize::try_from(v).ok())else{continue};
            if !boundaries.contains(&k)||a>=k||z<=k{continue}
            let Some((_,left,_))=primaries.iter().find(|(_,_,end)|*end==k)else{continue};
            let Some((_,_,right))=primaries.iter().find(|(_,start,_)|*start==k)else{continue};
            if a<*left||z>*right{continue}
        }else{scopes.push(exact[&i].2.clone());}
        let row=json!({"originalWindowIndex":i,"actualObservation":w,"originalLiteral":&source.raw[a..z],
            "originalByteSpan":[a,z],"independentOriginal":false});
        common::keep(&row,b,c)?;
        local.push(row);indices.insert(format!("w/{i}"));
    }
    if scopes.len()!=involved.len(){return Ok(Value::Null)}
    let graph=&source.row["native"]["semanticRelations"]["textual"];
    let mut projection=serde_json::Map::new();
    for key in ["localAcquiredRoleGraphs","jointSourceIncidence"]{
        let mut selected=Vec::new();
        for row in graph[key].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            if row["window"].as_str().is_some_and(|id|indices.contains(id)){
                common::keep(row,b,c)?;selected.push(row.clone());
            }
        }
        projection.insert(key.into(),json!(selected));
    }
    projection.insert("allSourceBytesObserved".into(),json!(false));
    projection.insert("semanticEntailmentEstablished".into(),json!(false));
    let mut pin=Value::Object(source.row.as_object().ok_or("E_TYPE: Creator full original")?.iter()
        .filter(|(k,_)|k.as_str()!="native").map(|(k,v)|(k.clone(),v.clone())).collect());
    pin["native"]=json!({"epistemic":"conditional-acquired-original-window-projection","claimsCanonicalTruth":false,
        "projectionOnly":true,"fullOriginalRetainedForGrounding":true,"acquiredWindowObservations":local,
        "semanticRelations":{"textual":projection}});
    common::keep(&pin,b,c)?;
    let mut projected=Value::Object(ctx.as_object().ok_or("E_TYPE: Creator document context")?.iter()
        .filter(|(k,_)|k.as_str()!="task").map(|(k,v)|(k.clone(),v.clone())).collect());
    projected["task"]=Value::Object(ctx["task"].as_object().ok_or("E_TYPE: Creator document task")?.iter()
        .filter(|(k,_)|!matches!(k.as_str(),"evidence"|"crossOriginalAnalogicalHypotheses"|"crossModalAcousticHypotheses"|"compositionDiagnostics")).map(|(k,v)|(k.clone(),v.clone())).collect());
    projected["task"]["evidence"]=json!([pin]);
    projected["task"]["compositionDiagnostics"]=json!({"schema":"asterion.creator-compact-document-recovery/1",
        "epistemic":"actual-same-original-conflict-projections","sameOriginal":true,"independentOriginals":false,
        "conflicts":conflicts,"blockedPaths":inventory["blockedPaths"],"sourceWindowReceipts":scopes,
        "coherentPartialDigest":common::digest("creator-cross-view-coherent-partial/1",&inventory["coherentPartial"],b,c)?,
        "direction":"Resolve only the disputed paths using the exact acquired local observations and their original byte addresses. Preserve the author's meaning and all non-disputed content. Any written policy span is an address in the full original, not a local slice.",
        "fullOriginalsAvailableForFinalGrounding":true,"canonicalTruth":false});
    let count=token_count(&projected,tokenizer,b,c)?;
    if count>trained{return Ok(Value::Null)}
    let result=json!({"schema":"asterion.creator-compact-document-plan/1","context":projected,
        "sourceRoots":[source.root],"sourceWindowReceipts":scopes,"tokenCount":count,"trainedContextSlots":trained,
        "originalAttemptDigest":common::digest("creator-cross-view-attempt/1",attempt,b,c)?,
        "actualProjectionContextDigest":common::digest("creator-cross-view-context/1",&projected,b,c)?,
        "allDisputedGroupsCovered":true,"originalBytesPreservedForGrounding":true,"independentOriginals":false});
    common::keep(&result,b,c)?;Ok(result)
}
pub(super) fn plan(original:&Value,ctx:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    match b.with_live_scope(|b|plan_inner(original,ctx,tokenizer,trained,b,c)){
        Ok(v)=>{common::keep(&v,b,c)?;Ok(v)},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&common::technical(&e.to_string())=>Ok(Value::Null),
        Err(e)=>Err(e)
    }
}

#[cfg(test)]mod tests{
    use super::*;
    use sha2::{Digest,Sha256};
    #[test]fn compact_original_recovery_preserves_unrelated_unseen_complete_fields()->Result<()>{
        let raw=format!("A chalk wall. 雨 fell. {}", "Irrelevant background sentence. ".repeat(1200));
        let root=format!("{:x}",Sha256::digest(raw.as_bytes()));
        let cut=raw.find("雨").unwrap();let distant=raw.find("Irrelevant").unwrap();
        let acquired=|a:usize,z:usize|json!({"operation":"interpret/text","complete":true,
            "outputSha256":format!("{:x}",Sha256::digest(&raw.as_bytes()[a..z])),
            "scope":{"windowKind":"primary","startByte":a,"endByte":z},
            "alternatives":[{"searchComplete":true,"independentlyAccepted":false,"value":{"observed":"actual-local-record"}}]});
        let context=json!({"task":{"objective":{"scope":"owner-authored"},"evidence":[{
            "root":root,"sha256":root,"bytes":raw.len(),"native":{"observations":[{"selection":{"text":raw}}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"text",
                "independentlyAccepted":false,"claimsCanonicalTruth":false,"allBytesInterpreted":true,
                "sourceBytes":raw.len(),"completedBytes":raw.len(),"windows":[acquired(0,cut),acquired(cut,distant),acquired(distant,raw.len())]}}}]}});
        let mut b=Budget::new(64<<20,30_000_000);let c=AtomicBool::new(false);
        let source=d::source(&context,&mut b,&c)?.unwrap();
        let material=|theme:Value|json!({"derivative":"K03","data":{"theme":theme},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]});
        let fragment=|i,a,z,v|->Result<Value>{Ok(json!({"roots":[root],"partitionReceipt":d::receipt(&source,i,a,z),
            "decoded":{"complete":true,"values":[{"value":creator_tree::type_proposal(&material(v))?}]}}))};
        let fragments=json!([fragment(0,0,cut,json!({"wall":{"finish":"chalk"},"local":{"alpha":true}}))?,
            fragment(1,cut,distant,json!({"wall":{"finish":"wet"},"local":{"beta":true}}))?,
            fragment(2,distant,raw.len(),json!({"local":{"distant":true}}))?]);
        let unresolved=super::super::compose_document_frontier(&fragments,&json!([root]),&context,&mut b,&c)?;
        assert_eq!(unresolved["complete"],false);
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]});
        let plan=super::plan(&unresolved,&context,&tokenizer,10_000,&mut b,&c)?;
        assert_eq!(plan["schema"],"asterion.creator-compact-document-plan/1");
        assert_eq!(plan["independentOriginals"],false);
        assert!(plan["tokenCount"].as_u64().unwrap()<10_000);
        let local=&plan["context"]["task"]["evidence"][0]["native"]["acquiredWindowObservations"];
        assert_eq!(local.as_array().unwrap().len(),2);
        assert_eq!(local[1]["originalLiteral"],&raw[cut..distant]);
        let learned=json!({"complete":true,"values":[{"value":creator_tree::type_proposal(&material(json!({
            "wall":{"finish":"wet chalk"},"local":{"alpha":false,"invented":true}})))?}]});
        let recovered=common::recover_document(&unresolved,&learned,&plan,&mut b,&c)?;
        assert_eq!(recovered["complete"],true);
        let actual=creator_tree::materialize_proposal(&recovered["values"][0]["value"])?;
        assert_eq!(actual["data"]["theme"]["wall"]["finish"],"wet chalk");
        assert_eq!(actual["data"]["theme"]["local"],json!({"alpha":true,"beta":true,"distant":true}));
        assert_eq!(recovered["values"][0]["compactDocumentTeaching"]["fullEquivalent"],false);
        assert_eq!(recovered["values"][0]["composition"]["independentOriginals"],false);
        Ok(())
    }
}
