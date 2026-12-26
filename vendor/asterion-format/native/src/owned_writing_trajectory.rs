//! Compact manuscript-local semantic trajectories for the actual learned
//! Writing encoder. Identical predicate/typed-argument tuples share a track
//! across source-local scopes. Preserve every observed scope, polarity and
//! speaker variant, not a purported current truth or a time-line oracle.
use super::*;

struct Variant{modality:Value,speaker:Value,scope:Value,negative:Value,anchors:Vec<Value>}
struct Track{predicate:Value,arguments:Value,variants:BTreeMap<String,Variant>}
/// Input records have already passed the acquired parser, signature,
/// source digest, exact source span and independent-acceptance checks.
/// Retain actual first/last presentation anchors and the digest/count of
/// all retained records. Repeated facts never multiply semantic meaning.
pub(super) fn trajectories(groups:Vec<Vec<Value>>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut tracks=Vec::<Track>::new();let mut index=BTreeMap::<String,usize>::new();
    for family in groups{
        for record in family{
            b.charge(1,c)?;let atom=&record[3];
            let signature=json!({"predicate":atom["predicate"],"arguments":atom["arguments"]});
            let key=digest("manuscript-typed-trajectory/1",&signature,b,c)?;
            let id=if let Some(i)=index.get(&key){*i}else{
                retain(&signature,b,c)?;b.reserve(128)?;
                let i=tracks.len();index.insert(key,i);tracks.push(Track{predicate:atom["predicate"].clone(),arguments:atom["arguments"].clone(),variants:BTreeMap::new()});i
            };
            let state=json!({"scope":atom["scope"],"negative":atom["negative"],"commitment":record[1],"speaker":record[2]});
            let state_key=digest("manuscript-trajectory-state/1",&state,b,c)?;
            if !tracks[id].variants.contains_key(&state_key){retain(&state,b,c)?;b.reserve(128)?;}
            let variant=tracks[id].variants.entry(state_key).or_insert_with(||Variant{modality:record[1].clone(),speaker:record[2].clone(),
                scope:atom["scope"].clone(),negative:atom["negative"].clone(),anchors:Vec::new()});
            let anchor=json!([record[0],record[4],record[5]]);
            retain(&anchor,b,c)?;variant.anchors.push(anchor);
        }
    }
    let mut packed=Vec::new();
    for track in tracks{
        let mut states=Vec::new();
        for (_,mut variant)in track.variants{
            let n=variant.anchors.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
            variant.anchors.sort_by(|a,z|a[0].as_u64().cmp(&z[0].as_u64()).then_with(||a[1].as_str().cmp(&z[1].as_str())).then_with(||a[2].as_str().cmp(&z[2].as_str())));
            variant.anchors.dedup();
            let anchors=Value::Array(variant.anchors);
            let records=anchors.as_array().unwrap().len();
            let first=anchors.get(0).ok_or("E_INTERNAL: empty narrative trajectory")?;
            let last=anchors.get(records-1).unwrap();
            let mut item=json!({"scope":variant.scope,"negative":variant.negative,"commitment":variant.modality,"speaker":variant.speaker,
                "anchors":if records==1{json!([first])}else{json!([first,last])},"retainedRecordCount":records});
            if records>2{item["retainedAnchorRosterDigest"]=json!(digest("manuscript-trajectory-retained-anchor-roster/1",&anchors,b,c)?);}
            retain(&item,b,c)?;states.push(item);
        }
        let n=states.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
        states.sort_by(|a,z|a["anchors"][0][0].as_u64().cmp(&z["anchors"][0][0].as_u64()));
        let records=states.iter().map(|s|s["retainedRecordCount"].as_u64().unwrap_or(0)).sum::<u64>();
        let item=json!({"predicate":track.predicate,"arguments":track.arguments,"states":states,"retainedRecordCount":records,
            "allObservedStateVariantsIncluded":true,"eventChronologyEstablished":false,"sameEntityEstablished":false});
        retain(&item,b,c)?;packed.push(item);
    }
    Ok(packed)
}
/// Keep every modality/polarity variant within any admitted exact scope.
/// If the whole trajectory cannot fit, admit independently ranked compact
/// scope groups rather than all-or-nothing dropping the protagonist.
fn scopes(track:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut by_scope=BTreeMap::<&str,Vec<Value>>::new();
    for state in track["states"].as_array().into_iter().flatten(){
        b.charge(1,c)?;let scope=state["scope"].as_str().ok_or("E_TYPE: actual narrative state scope")?;
        retain(state,b,c)?;by_scope.entry(scope).or_default().push(state.clone());
    }
    let mut result=Vec::new();
    for(_,states)in by_scope{
        let records=states.iter().map(|s|s["retainedRecordCount"].as_u64().unwrap_or(0)).sum::<u64>();
        let item=json!({"predicate":track["predicate"],"arguments":track["arguments"],"states":states,"retainedRecordCount":records,
            "allObservedStateVariantsIncluded":false,"allVariantsWithinThisScopeIncluded":true,"eventChronologyEstablished":false,"sameEntityEstablished":false});
        retain(&item,b,c)?;
        let last=item["states"].as_array().into_iter().flatten().filter_map(|s|s["anchors"].as_array().and_then(|a|a.last()).and_then(|a|a[0].as_u64())).max().unwrap_or(0);
        result.push((last,item));
    }
    // Rank complete scope groups by actual source presentation recency;
    // no repeated traversal of the state roster in sorting comparators.
    let n=result.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
    result.sort_by(|a,z|z.0.cmp(&a.0));
    Ok(result.into_iter().map(|(_,item)|item).collect())
}
pub(super) fn condition(program:&Value,context:&mut Value,groups:Vec<Vec<Value>>,parser_pin:&str,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let packed=trajectories(groups,b,c)?;
    let available=packed.iter().map(|t|t["retainedRecordCount"].as_u64().unwrap_or(0)).sum::<u64>();
    let total_states=packed.iter().map(|t|t["states"].as_array().map_or(0,Vec::len)).sum::<usize>();
    let mut report=json!({"schema":"asterion.writing-narrative-conditioning/2","available":available,"included":0,"availableStateVariants":total_states,"omittedStateVariants":total_states,
        "parserProgramDigest":parser_pin,"applied":false,"independentAcceptance":false,"canonicalWrite":false});
    if packed.is_empty(){return Ok(report)}
    let port=program["context_encode"]["token_input"].as_str().ok_or("E_MODEL: Writing trajectory encoder port")?;
    let capacity=usize::try_from(program["encoder"]["inputs"][port]["shape"][1].as_u64().ok_or("E_MODEL: Writing trajectory encoder extent")?)?;
    let tokenizer=&program["tokenizer"];let table=crate::native_program::value_bytes(tokenizer,b.max_bytes,0)?;
    b.reserve(table.checked_mul(4).ok_or("E_LIMIT: trajectory tokenizer workspace")?)?;b.charge(table.div_ceil(16)+1,c)?;
    let pieces=super::super::token_pieces(tokenizer)?;
    let count=|value:&Value,b:&mut Budget,c:&AtomicBool|->Result<usize>{b.with_live_scope(|b|{
        let extent=crate::native_program::value_bytes(value,b.max_bytes,0)?;
        b.reserve(extent.checked_mul(8).ok_or("E_LIMIT: trajectory encoding workspace")?)?;b.charge(extent.div_ceil(8)+1,c)?;
        Ok(super::super::encode_bytes(&serde_json::to_vec(value)?,tokenizer,&pieces,b,c)?.len())
    })};
    if count(context,b,c)? >= capacity{return Ok(report)}
    let max_piece=pieces.values().map(Vec::len).max().unwrap_or(1);
    let byte_bound=capacity.saturating_sub(2).saturating_mul(max_piece);
    let simple_bytes=max_piece==1&&tokenizer["merges"].as_array().is_some_and(|v|v.is_empty());
    context["manuscriptNarrative"]=json!({"schema":"asterion.manuscript-narrative/2",
        "epistemic":"unaccepted acquired source readings across manuscript presentation order; state changes and alternative speakers can be intentional",
        "anchorColumns":["section","literalSha256","spanSha256"],"trajectories":[]});
    let mut included=0u64;let mut anchors=0usize;let mut states=0usize;let mut full=0usize;let mut scoped=0usize;
    let mut used=serde_json::to_vec(context)?.len();let mut selected=0usize;
    let mut admit=|candidate:&Value,context:&mut Value,b:&mut Budget,c:&AtomicBool|->Result<bool>{
        let bytes=serde_json::to_vec(candidate)?.len();b.charge(bytes as u64+1,c)?;
        let extent=used.saturating_add(bytes).saturating_add(usize::from(selected>0));
        if extent>byte_bound{return Ok(false)}
        context["manuscriptNarrative"]["trajectories"].as_array_mut().ok_or("E_TYPE: narrative trajectory context")?.push(candidate.clone());
        let fits=if simple_bytes{extent.saturating_add(2)<=capacity}else{count(context,b,c)?<=capacity};
        if fits{used=extent;selected+=1;included=included.saturating_add(candidate["retainedRecordCount"].as_u64().unwrap_or(0));
            states=states.saturating_add(candidate["states"].as_array().map_or(0,Vec::len));
            anchors=anchors.saturating_add(candidate["states"].as_array().into_iter().flatten().map(|s|s["anchors"].as_array().map_or(0,Vec::len)).sum::<usize>());}
        else{context["manuscriptNarrative"]["trajectories"].as_array_mut().unwrap().pop();}
        Ok(fits)
    };
    for track in &packed{
        if admit(track,context,b,c)?{full+=1;continue}
        for scope in scopes(track,b,c)?{if admit(&scope,context,b,c)?{scoped+=1;}}
    }
    if selected==0{context.as_object_mut().ok_or("E_TYPE: Writing context record")?.remove("manuscriptNarrative");return Ok(report)}
    let tokens=count(context,b,c)?;if tokens>capacity{return Err("E_INTEGRITY: exact narrative trajectory admission changed".into())}
    report["included"]=json!(included);report["representedRetainedRecords"]=json!(included);report["transmittedExactAnchors"]=json!(anchors);
    report["omittedMiddleAnchors"]=json!(included.saturating_sub(anchors as u64));report["includedStateVariants"]=json!(states);report["omittedStateVariants"]=json!(total_states.saturating_sub(states));
    report["applied"]=json!(true);report["fullTrajectories"]=json!(full);report["partialScopeTracks"]=json!(scoped);
    report["tokenCount"]=json!(tokens);report["capacity"]=json!(capacity);
    report["meaningEstablished"]=json!(false);Ok(report)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_token_admission_retains_long_repeated_state_history_and_distinct_scopes()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let record=|n:u64,scope:&str,negative:bool,modality:&str,speaker:Value|json!([n,modality,speaker,
            {"predicate":"holds","arguments":[{"entity":"雪","type":"character"},{"entity":"鍵","type":"relic"}],"scope":scope,"negative":negative},
            format!("{n:064x}"),format!("{:064x}",n+1000)]);
        let mut first=(1..=90).map(|n|record(n,"early",false,"asserted",Value::Null)).collect::<Vec<_>>();
        first.push(record(91,"early",true,"quoted",json!("別")));
        let later=vec![record(92,"later",true,"asserted",Value::Null)];
        let groups=vec![first,later];
        let raw_len=serde_json::to_vec(&groups)?.len();
        let packed=trajectories(groups.clone(),&mut b,&cancel)?;
        assert_eq!(packed.len(),1);assert_eq!(packed[0]["states"].as_array().unwrap().len(),3);
        assert!(serde_json::to_vec(&packed)?.len()<raw_len/8);
        let state=&packed[0]["states"][0];assert_eq!(state["retainedRecordCount"],90);
        assert_eq!(state["anchors"][0][0],1);assert_eq!(state["anchors"][1][0],90);
        assert!(state["retainedAnchorRosterDigest"].as_str().is_some_and(|s|s.len()==64));
        assert_eq!(packed[0]["states"][1]["speaker"],"別");assert_eq!(packed[0]["states"][2]["scope"],"later");
        let pieces=(0..=255u16).map(|byte|((8+byte).to_string(),json!([byte]))).collect::<serde_json::Map<_,_>>();
        let mut program=json!({"tokenizer":{"bos":1,"eos":2,"pad":0,"byte_offset":8,"pieces":pieces,"merges":[]},
            "context_encode":{"token_input":"tokens"},"encoder":{"inputs":{"tokens":{"shape":[1,4096]}}}});
        let original=json!({"brief":"Continue the original quest."});let mut context=original.clone();
        let report=condition(&program,&mut context,groups.clone(),&"a".repeat(64),&mut b,&cancel)?;
        assert_eq!(report["representedRetainedRecords"],92);assert_eq!(report["transmittedExactAnchors"],4);
        assert_eq!(report["omittedMiddleAnchors"],88);assert_eq!(report["includedStateVariants"],3);
        assert_eq!(report["fullTrajectories"],1);
        let full_tokens=report["tokenCount"].as_u64().unwrap();
        program["encoder"]["inputs"]["tokens"]["shape"][1]=json!(full_tokens-1);let mut partial=original.clone();
        let reduced=condition(&program,&mut partial,groups,&"a".repeat(64),&mut b,&cancel)?;
        assert!(reduced["partialScopeTracks"].as_u64().unwrap_or(0)>0);
        assert!(reduced["omittedStateVariants"].as_u64().unwrap_or(0)>0);
        assert_eq!(partial["brief"],original["brief"]);
        Ok(())
    }
}
