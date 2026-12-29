//! Recover genuinely cross-original construction discrepancies by running
//! the existing learned Creator against a compact exact bridge of its own
//! acquired source observations and competing complete local proposals.
//! The original full context remains the only grounding authority.
use super::*;
pub(super) fn digest(domain:&str,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    crate::operative::digest_metered(domain,v,&mut|n|b.charge(n,c))
}
pub(super) fn keep(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=crate::native_program::value_bytes(v,b.max_bytes,0)?;
    b.reserve(n.checked_add(256).ok_or("E_LIMIT: compact cross-original recovery")?)?;b.charge(n.div_ceil(8)+1,c)
}
pub(super) fn technical(e:&str)->bool{["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.starts_with(p))}
fn plan_inner(original:&Value,context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let attempt=&original["bounded_search"]["composition"];
    let inventory=&attempt["reconciliation"];
    if original["complete"]==true||inventory["schema"]!="asterion.creator-composition-reconciliation/1"||
        inventory["canonicalTruth"]!=false||inventory["independentlyAccepted"]!=false{return Ok(Value::Null)}
    let Some(conflicts)=inventory["conflicts"].as_array().filter(|v|!v.is_empty())else{return Ok(Value::Null)};
    let Some(groups)=inventory["sourceGroups"].as_array().filter(|v|v.len()>1)else{return Ok(Value::Null)};
    let mut group_index=BTreeMap::<&str,usize>::new();
    for(i,group)in groups.iter().enumerate(){for value in rows(group)?{
        let root=root(value)?;if group_index.insert(root,i).is_some(){return Ok(Value::Null)}
    }}
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(Value::Null)};
    let mut source_index=BTreeMap::<&str,&Value>::new();
    for row in evidence{b.charge(1,c)?;let Some(root)=row["root"].as_str().filter(|r|row["sha256"]==*r)else{return Ok(Value::Null)};
        if source_index.insert(root,row).is_some(){return Ok(Value::Null)}}
    if source_index.keys().copied().collect::<BTreeSet<_>>()!=group_index.keys().copied().collect::<BTreeSet<_>>(){return Ok(Value::Null)}
    let mut involved=BTreeSet::<&str>::new();
    for conflict in conflicts{
        b.charge(1,c)?;
        let Some(alternatives)=conflict["alternatives"].as_array().filter(|a|a.len()>1)else{return Ok(Value::Null)};
        for alternative in alternatives{
            if alternative["valueDigest"]!=digest("creator-composition-alternative/1",&alternative["value"],b,c)?{return Ok(Value::Null)}
            for source in alternative["sourceGroups"].as_array().into_iter().flatten().flat_map(|g|g.as_array().into_iter().flatten()){
                let Some(root)=source.as_str().filter(|r|group_index.contains_key(r))else{return Ok(Value::Null)};involved.insert(root);
            }
        }
    }
    if involved.len()<2{return Ok(Value::Null)}
    let mut linked=BTreeSet::<&str>::new();let mut text_bridges=Vec::new();let mut multimodal=Vec::new();
    let task=&context["task"];
    if task["crossOriginalRelationHypotheses"]["schema"]=="asterion.creator-cross-original-relations/1"{
        for bridge in task["crossOriginalRelationHypotheses"]["bridgeGroups"].as_array().into_iter().flatten(){
            b.charge(1,c)?;
            let Some(roots)=bridge["originals"].as_object()else{continue};
            // Keep complete actual local joint-role records. No sampling
            // or mixing of fields across acquired alternatives.
            let selected=roots.iter().filter(|(r,_)|involved.contains(r.as_str())).collect::<Vec<_>>();
            if selected.iter().filter_map(|(r,_)|group_index.get(r.as_str())).collect::<BTreeSet<_>>().len()<2{continue}
            let originals=selected.iter().map(|(r,v)|((*r).clone(),(*v).clone())).collect::<serde_json::Map<_,_>>();
            linked.extend(selected.iter().map(|(r,_)|r.as_str()));
            let mut exact=bridge.clone();exact["originals"]=Value::Object(originals);keep(&exact,b,c)?;text_bridges.push(exact);
        }
    }
    if task["multimodalSpatialHypotheses"]["schema"]=="asterion.creator-multimodal-spatial-synthesis/1"{
        for relation in task["multimodalSpatialHypotheses"]["relations"].as_array().into_iter().flatten(){
            b.charge(1,c)?;let Some(text)=relation["textSourceRoot"].as_str().filter(|r|involved.contains(r))else{continue};
            let mut comparisons=Vec::new();
            for observation in relation["imageComparisons"].as_array().into_iter().flatten(){
                let Some(image)=observation["imageSourceRoot"].as_str().filter(|r|involved.contains(r))else{continue};
                if group_index[image]==group_index[text]{continue}
                linked.insert(image);linked.insert(text);comparisons.push(observation.clone());
            }
            if comparisons.is_empty(){continue}
            // Preserve exact conflicting conditional projections as well
            // as compatible ones; neither establishes scene/identity truth.
            let mut row=relation.clone();row["imageComparisons"]=json!(comparisons);
            row["state"]=json!("projected-exact-cross-group-comparisons");
            keep(&row,b,c)?;multimodal.push(row);
        }
    }
    // Every disputed source must participate in an actual cross-group
    // bridge. Otherwise the existing recovery can use all original context
    // rather than pretending an omitted conflict was studied.
    if linked!=involved{return Ok(Value::Null)}
    let mut pins=Vec::new();
    for root in &involved{
        let src=source_index[root];
        // These are expressly projections, not claimed complete originals
        // or second independent acquisitions. Exact original bytes remain
        // available in the final full grounding context.
        let mut row=json!({"root":root,"sha256":src["sha256"],"mime":src["mime"],"bytes":src["bytes"],"groups":src["groups"],
            "provenance":src["provenance"],"rightsReceipt":src["rightsReceipt"],
            "native":{"epistemic":"conditional-acquired-cross-original-projection","claimsCanonicalTruth":false,
                "projectionOnly":true,"fullOriginalRetainedForGrounding":true}});
        if let Some(value)=src["native"].get("referenceCustody"){row["native"]["referenceCustody"]=value.clone();}
        keep(&row,b,c)?;pins.push(row);
    }
    let mut projected=Value::Object(context.as_object().ok_or("E_TYPE: actual captured Creator context")?.iter()
        .filter(|(k,_)|k.as_str()!="task").map(|(k,v)|(k.clone(),v.clone())).collect());
    projected["task"]=Value::Object(task.as_object().ok_or("E_TYPE: actual captured Creator task")?.iter()
        .filter(|(k,_)|!matches!(k.as_str(),"evidence"|"crossOriginalRelationHypotheses"|"multimodalSpatialHypotheses"|"crossOriginalAnalogicalHypotheses"|"crossModalAcousticHypotheses"|"compositionDiagnostics"))
        .map(|(k,v)|(k.clone(),v.clone())).collect());
    projected["task"]["evidence"]=json!(pins);
    if let Some(fields)=projected["task"].as_object_mut(){
        // Remove duplicate full-source derived graph, replacing with exact
        // cross-group witnesses. Owner objective, scores, scope, selected
        // profiles, all other source synthesis and catalogs stay intact.
        fields.remove("crossOriginalRelationHypotheses");fields.remove("multimodalSpatialHypotheses");
        fields.remove("compositionDiagnostics");
    }
    // Keep the acquired decoder's familiar signed relation field names
    // and exact record addresses, rather than replacing them with prose.
    // These projected graphs are never used as independent source custody.
    if !text_bridges.is_empty(){
        let mut graph=Value::Object(task["crossOriginalRelationHypotheses"].as_object().unwrap().iter().filter(|(k,_)|k.as_str()!="bridgeGroups").map(|(k,v)|(k.clone(),v.clone())).collect());
        graph["bridgeGroups"]=json!(text_bridges);
        graph["crossGroupProjectionOnly"]=json!(true);
        projected["task"]["crossOriginalRelationHypotheses"]=graph;
    }
    if !multimodal.is_empty(){
        let mut graph=Value::Object(task["multimodalSpatialHypotheses"].as_object().unwrap().iter().filter(|(k,_)|k.as_str()!="relations").map(|(k,v)|(k.clone(),v.clone())).collect());
        graph["relations"]=json!(multimodal);
        graph["crossGroupProjectionOnly"]=json!(true);
        projected["task"]["multimodalSpatialHypotheses"]=graph;
    }
    projected["task"]["compositionDiagnostics"]=json!({"schema":"asterion.creator-compact-cross-source-recovery/1",
        "epistemic":"actual-acquired-complete-conflict-alternatives-and-source-projections",
        "conflicts":conflicts,"blockedPaths":inventory["blockedPaths"],"sourceGroups":groups,
        "coherentPartialDigest":digest("creator-cross-view-coherent-partial/1",&inventory["coherentPartial"],b,c)?,
        "crossOriginalRecordCount":projected["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"].as_array().map_or(0,Vec::len),
        "crossModalComparisonCount":projected["task"]["multimodalSpatialHypotheses"]["relations"].as_array().map_or(0,Vec::len),
        "direction":"Use the actual linked source observations and competing complete local hypotheses to propose a coherent complete typed Knowledge construction. Resolve disputed paths only; all non-disputed authored and source-specific proposal values remain unchanged. Similar literals and compatible projections do not establish common identity, scene, or causation.",
        "fullOriginalsAvailableForFinalGrounding":true,"canonicalTruth":false});
    let count=token_count(&projected,tokenizer,b,c)?;
    if count>trained{return Ok(Value::Null)}
    let result=json!({"schema":"asterion.creator-compact-cross-source-plan/1","context":projected,
        "sourceRoots":involved,"tokenCount":count,"trainedContextSlots":trained,
        "originalAttemptDigest":digest("creator-cross-view-attempt/1",attempt,b,c)?,
        "actualProjectionContextDigest":digest("creator-cross-view-context/1",&projected,b,c)?,
        "allDisputedGroupsCovered":true,"originalBytesPreservedForGrounding":true});
    keep(&result,b,c)?;Ok(result)
}
pub(super) fn plan(original:&Value,context:&Value,tokenizer:&Value,trained:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    match b.with_live_scope(|b|plan_inner(original,context,tokenizer,trained,b,c)){
        Ok(v)=>{keep(&v,b,c)?;Ok(v)},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&technical(&e.to_string())=>Ok(Value::Null),
        Err(e)=>Err(e)
    }
}
// Only install complete learned values at exact disputed paths. The
// coherent partial is the incumbent, never a template for invented output.
fn fill(candidate:&mut Value,path:&str,learned:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(value)=candidate_at(learned,path)else{return Ok(false)};
    let Some(tail)=path.strip_prefix('/')else{return Ok(false)};
    let mut fields=tail.split('/').map(|v|v.replace("~1","/").replace("~0","~")).collect::<Vec<_>>();
    let Some(last)=fields.pop()else{return Ok(false)};
    let mut at=candidate;let mut parent=String::new();
    for key in fields{
        b.charge(1,c)?;
        at=if at.is_array()&&(root_records(&parent)||parent==format!("{WRITTEN_POLICY}/rules")){
            let Some(rows)=at.as_array_mut()else{return Ok(false)};
            let Some(index)=rows.iter().position(|r|keyed(r)==Some(key.as_str()))else{return Ok(false)};
            &mut rows[index]
        }else{let Some(child)=at.get_mut(&key)else{return Ok(false)};child};
        parent=path_to(&parent,&key);
    }
    keep(value,b,c)?;
    if let Some(object)=at.as_object_mut(){
        if object.contains_key(&last){return Ok(false)}
        object.insert(last,value.clone());return Ok(true)
    }
    if at.is_array()&&(root_records(&parent)||parent==format!("{WRITTEN_POLICY}/rules")){
        // A complete disputed keyed record may be absent from partial.
        // Existing array order is preserved; never overwrite another row.
        if keyed(value)!=Some(last.as_str()){return Ok(false)}
        let rows=at.as_array_mut().unwrap();if rows.iter().any(|r|keyed(r)==Some(last.as_str())){return Ok(false)}
        rows.push(value.clone());return Ok(true)
    }
    Ok(false)
}
pub(super) fn recover(original:&Value,revised:&Value,plan:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    recover_inner(original,revised,plan,false,b,c)
}
pub(super) fn recover_document(original:&Value,revised:&Value,plan:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    recover_inner(original,revised,plan,true,b,c)
}
fn recover_inner(original:&Value,revised:&Value,plan:&Value,same_document:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let attempt=&original["bounded_search"]["composition"];
    let inventory=&attempt["reconciliation"];
    let schema=if same_document{"asterion.creator-compact-document-plan/1"}else{"asterion.creator-compact-cross-source-plan/1"};
    if plan["schema"]!=schema||revised["complete"]!=true||
        plan["originalAttemptDigest"]!=digest("creator-cross-view-attempt/1",attempt,b,c)?||
        plan["actualProjectionContextDigest"]!=digest("creator-cross-view-context/1",&plan["context"],b,c)?{return Ok(original.clone())}
    if same_document{
        // Reopening a compact plan requires the same complete window
        // roster, not just another byte-identical value with a new scope.
        let Some(receipts)=plan["sourceWindowReceipts"].as_array().filter(|v|!v.is_empty())else{return Ok(original.clone())};
        let Some(full)=attempt["documentWindowReceipts"].as_array()else{return Ok(original.clone())};
        let expected=inventory["conflicts"].as_array().into_iter().flatten().flat_map(|r|r["alternatives"].as_array().into_iter().flatten())
            .flat_map(|a|a["sourceWindowIndices"].as_array().into_iter().flatten()).filter_map(Value::as_u64).collect::<BTreeSet<_>>();
        let mut actual=BTreeSet::new();
        for proof in receipts{
            b.charge(1,c)?;
            if proof["independentOriginal"]!=false||plan["sourceRoots"]!=json!([proof["sourceRoot"]])||
                !full.iter().any(|r|r["sourceWindow"]==*proof){return Ok(original.clone())}
            let Some(i)=proof["originalWindowIndex"].as_u64()else{return Ok(original.clone())};
            if !actual.insert(i){return Ok(original.clone())}
        }
        if actual!=expected||actual.len()<2{return Ok(original.clone())}
    }
    let Some(paths)=inventory["blockedPaths"].as_array().filter(|v|!v.is_empty())else{return Ok(original.clone())};
    let mut results=BTreeMap::<String,Value>::new();
    for row in revised["values"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let result=b.with_live_scope(|b|->Result<Option<Value>>{
            let raw=&row["value"];keep(raw,b,c)?;
            let Ok(learned)=creator_tree::materialize_proposal(raw)else{return Ok(None)};
            let mut candidate=inventory["coherentPartial"].clone();keep(&candidate,b,c)?;
            if learned["derivative"]!=candidate["derivative"]{return Ok(None)}
            for path in paths{let Some(path)=path.as_str()else{return Ok(None)};
                if !fill(&mut candidate,path,&learned,b,c)?{return Ok(None)}
            }
            if candidate["derivative"]=="K02"&&candidate["data"]["methodology"]["writtenPolicy"]["source"].is_string(){
                let mut metering=false;
                if let Err(e)=written_rules::evaluate(&candidate["data"]["methodology"]["writtenPolicy"],&Value::Null,&Value::Null,|n|{let r=b.charge(n,c);metering|=r.is_err();r}){
                    if metering{return Err(e)}return Ok(None)
                }
            }
            let Ok(tree)=creator_tree::type_proposal(&candidate)else{return Ok(None)};
            let mut selected=row.clone();selected["value"]=tree;
            selected["likelihoodAppliesToRawLearnedTreeOnly"]=json!(true);
            selected["preReconciliationTree"]=raw.clone();
            let teaching=if same_document{"compactDocumentTeaching"}else{"compactCrossSourceTeaching"};
            selected[teaching]=json!({"tree":raw,"context":plan["context"],"fullEquivalent":learned==candidate});
            let resolution=dispute_readback(&candidate,inventory,b,c)?;
            selected["composition"]=json!({"state":if same_document{"compact-document-learned-recovery"}else{"compact-cross-source-learned-recovery"},"unresolvedAttempt":attempt,
                "sourceRoots":plan["sourceRoots"],"resolvedDisputedPaths":paths,"actualLearnedContextDigest":plan["actualProjectionContextDigest"],
                "coherentSourceContentPreserved":true,"allDisputedGroupsCovered":true,"conflictResolutionReadback":resolution,
                "fullOriginalGroundingRequired":true,"independentlyAccepted":false,"canonicalWrite":false});
            if same_document{
                selected["composition"]["sameOriginal"]=json!(true);
                selected["composition"]["sourceWindowReceipts"]=plan["sourceWindowReceipts"].clone();
                selected["composition"]["independentOriginals"]=json!(false);
            }
            Ok(Some(selected))
        })?;
        if let Some(value)=result{
            let key=digest("creator-cross-view-recovered-tree/1",&value["value"],b,c)?;
            if let Some(prior)=results.get(&key){if prior["value"]!=value["value"]{return Err("E_INTEGRITY: compact cross-source recovery collision".into())}}
            else{keep(&value,b,c)?;results.insert(key,value);}
        }
    }
    if results.len()!=1{return Ok(original.clone())}
    let mut result=revised.clone();result["values"]=json!([results.into_values().next().unwrap()]);
    result["bounded_search"]["composition"]=result["values"][0]["composition"].clone();
    keep(&result,b,c)?;Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn compact_cross_view_decode_retains_non_disputed_actual_material()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,30_000_000);
        let a="a".repeat(64);let z="z".repeat(64);
        let proposal=|material:&str,local:Value|json!({"derivative":"K03","data":{"theme":{"shared":{"material":material},"local":local}},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]});
        let first=proposal("stone",json!({"alpha":true}));let second=proposal("wood",json!({"beta":true}));
        let coherent=proposal("",json!({"alpha":true,"beta":true}));
        let mut coherent=coherent;coherent["data"]["theme"]["shared"].as_object_mut().unwrap().remove("material");
        let disputed="/data/theme/shared/material";
        let variants=vec![json!({"value":"stone","valueDigest":digest("creator-composition-alternative/1",&json!("stone"),&mut b,&c)?,"sourceGroups":[[a]]}),
            json!({"value":"wood","valueDigest":digest("creator-composition-alternative/1",&json!("wood"),&mut b,&c)?,"sourceGroups":[[z]]})];
        let original=json!({"complete":false,"values":[],"bounded_search":{"composition":{"reconciliation":{
            "schema":"asterion.creator-composition-reconciliation/1","coherentPartial":coherent,
            "conflicts":[{"path":disputed,"alternatives":variants}],"blockedPaths":[disputed],"sourceGroups":[[a],[z]],
            "canonicalTruth":false,"independentlyAccepted":false}}}});
        let source=|root:&str|json!({"root":root,"sha256":root,"mime":"text/plain","bytes":20000,"groups":[root],
            "native":{"observations":[{"selection":{"text":"x".repeat(20000)}}]}});
        let bridge=json!({"literal":"shared role","originals":{(a.clone()):[{"sourceRoot":a,"recordIndex":0,"jointFields":{"subject":"shared role","material":"stone"}}],
            (z.clone()):[{"sourceRoot":z,"recordIndex":0,"jointFields":{"subject":"shared role","material":"wood"}}]},"sameEntityEstablished":false});
        let context=json!({"ownerExportPolicy":{"scope":"private"},"task":{"objective":{"goals":{"owner":"exact"}},"evidence":[source(&a),source(&z)],
            "crossOriginalRelationHypotheses":{"schema":"asterion.creator-cross-original-relations/1","bridgeGroups":[bridge]}}});
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let tokenizer=json!({"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]});
        let plan=plan(&original,&context,&tokenizer,10000,&mut b,&c)?;
        assert_eq!(plan["schema"],"asterion.creator-compact-cross-source-plan/1");
        assert!(plan["tokenCount"].as_u64().unwrap()<10000);
        assert_eq!(plan["context"]["task"]["objective"],context["task"]["objective"]);
        assert_eq!(plan["context"]["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"][0],bridge);
        let actual=proposal("glass",json!({"alpha":false,"foreign":999}));
        let learned=json!({"complete":true,"values":[{"value":creator_tree::type_proposal(&actual)?,"tokens":[12]}]});
        let recovered=recover(&original,&learned,&plan,&mut b,&c)?;
        assert_eq!(recovered["complete"],true);
        let value=creator_tree::materialize_proposal(&recovered["values"][0]["value"])?;
        assert_eq!(value["data"]["theme"]["shared"]["material"],"glass");
        assert_eq!(value["data"]["theme"]["local"],json!({"alpha":true,"beta":true}));
        assert_eq!(recovered["values"][0]["compactCrossSourceTeaching"]["fullEquivalent"],false);
        assert_ne!(first,second);
        let mut disconnected=context.clone();disconnected["task"]["crossOriginalRelationHypotheses"]["bridgeGroups"]=json!([]);
        assert!(super::plan(&original,&disconnected,&tokenizer,10000,&mut b,&c)?.is_null());
        Ok(())
    }
}
