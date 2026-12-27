//! Independent verification of E09 proposal usability before materialization:
//! exact captured cross-K binding contracts and the actual native Theme
//! inheritance/composition resolver. No new canonical or package authority.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::{AtomicBool,Ordering}};

fn pointer(parent:&str,key:&str)->String{format!("{parent}/{}",key.replace('~',"~0").replace('/',"~1"))}
fn claim(path:&str,subject:&str,predicate:&str,object:&str,root:Option<&str>,state:&str,association:&str,detail:Value)->Value{
    json!({"path":path,"sourceRoot":root,"left":subject,"right":object,"predicate":predicate,"metric":Value::Null,
        "state":state,"exactSourceContradiction":state=="contradicted",
        "observations":[{"association":association,"actual":detail}],"canonicalTruth":false})
}
fn add(out:&mut Vec<Value>,row:Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let size=crate::native_program::value_bytes(&row,b.max_bytes,0)?;
    b.reserve(size.checked_add(64).ok_or("E_LIMIT: Creator use diagnostic")?)?;
    b.charge(size.div_ceil(16)+1,c)?;out.push(row);Ok(())
}
fn marker(v:&Value)->Option<(&str,&str)>{
    let m=v.as_object().filter(|m|m.len()==1)?;
    let(k,val)=m.iter().next()?;
    Some((k.as_str(),val.as_str()?))
}
fn bindings(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut out=Vec::new();
    fn visit(v:&Value,path:&str,context:&Value,out:&mut Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(path.len()as u64+1,c)?;
        if let Some((kind,target))=marker(v){
            // Exact markers use actual captured catalogs, not an approximate
            // name match. Local nativeRef may be installed by later closure
            // lowering and therefore an absent local key is not a verdict.
            let field=match kind{"nativeFit"=>"fittedKnowledge","nativeFitResource"=>"fittedResources",
                "nativeResource"=>"availableResources","ownedAsset"=>"availableAssets",_=>""};
            if !field.is_empty(){
                if let Some(catalog)=context[field].as_object(){
                    let actual=catalog.get(target);
                    let usable=actual.is_some_and(|entry|match kind{
                        "nativeFit"=>entry.get("value").is_some(),
                        "nativeFitResource"=>entry["resource"].is_object()&&entry["fit"].as_str().is_some_and(|f|context["fittedKnowledge"].get(f).is_some()),
                        "nativeResource"=>entry["origin"]=="observed-input"&&entry["state"]=="materialized-evidence"&&
                            entry["claimsCanonicalTruth"]==false&&entry["evidence"].as_array().is_some_and(|e|!e.is_empty())&&entry["descriptor"].is_object(),
                        "ownedAsset"=>entry.get("descriptor").is_some(),_=>false});
                    add(out,claim(path,path,"bind-exact-captured-resource",kind,None,if usable{"supported"}else{"contradicted"},
                        "exact-catalog-binding",json!({"marker":kind,"requested":target,"catalogPointer":format!("/{field}"),
                            "targetPresent":actual.is_some(),"bindingUsable":usable,"semanticTruthEstablished":false})),b,c)?;
                    return Ok(())
                }
            }
        }
        match v{
            Value::Object(m)=>for(key,value)in m{visit(value,&pointer(path,key),context,out,b,c)?;},
            Value::Array(a)=>for(i,value)in a.iter().enumerate(){visit(value,&format!("{path}/{i}"),context,out,b,c)?;},
            _=>{}
        }Ok(())
    }
    visit(candidate,"",context,&mut out,b,c)?;
    // Fitted/induced program markers have a stronger independent condition:
    // exact receiving native kernel, contract, and actual measured catalog.
    if let Some(mechanisms)=candidate["mechanisms"].as_array(){
        if !mechanisms.iter().any(|row|marker(&row["program"]).is_some_and(|(kind,_)|matches!(kind,"nativeFitProgram"|"nativeInduction"))){return Ok(out)}
        let digest=|value:&Value,b:&mut Budget|crate::operative::digest_metered("creator-compatible-program-contract/1",value,&mut|n|b.charge(n,c));
        let mut fitted_index=BTreeMap::<String,Vec<&str>>::new();
        if let Some(catalog)=context["fittedKnowledge"].as_object(){for(key,fit)in catalog{
            b.charge(1,c)?;if fit["contract"].is_object()&&fit["program"].is_object(){
                b.reserve(key.len()as u64+128)?;
                fitted_index.entry(digest(&fit["contract"],b)?).or_default().push(key);
            }
        }}
        let mut induction_index=BTreeMap::<String,BTreeSet<&str>>::new();
        if let Some(catalog)=context["observedMechanisms"].as_array(){for observed in catalog{
            b.charge(1,c)?;if let Some(key)=observed["mechanism"].as_str().filter(|_|observed["contract"].is_object()){
                b.reserve(key.len()as u64+128)?;
                induction_index.entry(digest(&observed["contract"],b)?).or_default().insert(key);
            }
        }}
        for(i,row)in mechanisms.iter().enumerate(){
            b.charge(1,c)?;
            let Some((kind,target))=marker(&row["program"])else{continue};
            let path=format!("/mechanisms/{i}/program");
            let contract_digest=digest(&row["contract"],b)?;
            let compatible=match kind{
                "nativeFitProgram"=>{
                    let Some(catalog)=context["fittedKnowledge"].as_object()else{continue};
                    let requested=catalog.get(target);
                    let correct_kernel=row["kernel"]=="native.program";
                    let exact=requested.is_some_and(|fit|fit["contract"]==row["contract"]&&fit["program"].is_object())&&correct_kernel;
                    let alternatives=fitted_index.get(&contract_digest).into_iter().flatten().filter(|key|
                        correct_kernel&&catalog[**key]["contract"]==row["contract"]).copied().collect::<Vec<_>>();
                    let requested_digest=requested.map(|r|digest(&r["contract"],b)).transpose()?;
                    Some((exact,json!({"requested":target,"catalogPointer":"/fittedKnowledge",
                        "expectedContractDigest":contract_digest,"actualContractDigest":requested_digest,
                        "compatibleCapturedTargets":alternatives,"nativeKernelMatches":correct_kernel})))
                },
                "nativeInduction"=>{
                    let Some(catalog)=context["observedMechanisms"].as_array()else{continue};
                    let kernel=row["kernel"]=="native.program"&&row["contract"]["effects"]==json!([]);
                    let exact=kernel&&catalog.iter().any(|e|e["mechanism"]==target&&e["contract"]==row["contract"]);
                    let alternatives=induction_index.get(&contract_digest).into_iter().flatten().filter(|key|
                        kernel&&catalog.iter().any(|e|e["mechanism"].as_str()==Some(**key)&&e["contract"]==row["contract"])).copied().collect::<Vec<_>>();
                    Some((exact,json!({"requested":target,"catalogPointer":"/observedMechanisms",
                        "expectedContractDigest":contract_digest,"compatibleCapturedTargets":alternatives,"nativeKernelMatches":kernel,
                        "inducedLawEstablished":false})))
                },
                _=>None,
            };
            if let Some((valid,detail))=compatible{
                add(&mut out,claim(&path,&path,"bind-compatible-native-program",kind,None,if valid{"supported"}else{"contradicted"},
                    "exact-catalog-program-contract",detail),b,c)?;
            }
        }
    }
    Ok(out)
}
struct Frozen<'a>{plan:&'a Value,root:&'a str}
fn frozen<'a>(context:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Frozen<'a>>>{
    let plan=&context["task"]["objective"]["goals"]["themeCreation"];
    if plan["schema"]!="asterion.theme-creation-draft/1"{return Ok(None)}
    if !plan["selection"]["atoms"].is_object()||!plan["scores"].is_object(){return Ok(None)}
    let extent=crate::native_program::value_bytes(&plan["selection"],b.max_bytes,0)?;
    b.charge(extent.div_ceil(8)+1,c)?;
    if plan["selectionDigest"].as_str()!=Some(crate::operative::digest("theme-atomic-selection",&plan["selection"])?.as_str()){return Ok(None)}
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(None)};
    let mut selected=None;
    for row in evidence{
        b.charge(1,c)?;
        if row["native"]["themeCreation"]!=*plan{continue}
        let Some(root)=row["root"].as_str()else{continue};
        if row["sha256"]!=root{continue}
        let Some(observations)=row["native"]["observations"].as_array()else{continue};
        let Some(text)=observations.iter().find_map(|r|r["selection"]["text"].as_str())else{continue};
        b.charge(text.len()as u64/8+1,c)?;
        if row["bytes"]!=text.len()as u64||format!("{:x}",Sha256::digest(text.as_bytes()))!=root{continue}
        let identical=b.with_live_scope(|b|{
            b.reserve((text.len()as u64).checked_mul(8).ok_or("E_LIMIT: Theme selection bytes")?)?;
            Ok(serde_json::from_str::<Value>(text).ok().as_ref()==Some(plan))
        })?;
        if identical{
            if selected.is_some(){return Ok(None)}
            selected=Some(Frozen{plan,root});
        }
    }Ok(selected)
}
fn technical(error:&str)->bool{
    error.starts_with("E_RESOURCE")||error.starts_with("E_BUDGET")||error.starts_with("E_LIMIT")||error.starts_with("E_SCOPE_UNLOADED")
}
/// Reuse the actual native independent K03 verifier, with the remaining
/// authorized memory/work, not a second hand-written acceptance rubric.
fn verify<T>(b:&mut Budget,c:&AtomicBool,f:impl FnOnce(&mut crate::operative::Budget<'_>)->Result<T>)->Result<std::result::Result<T,String>>{
    let available=b.max_bytes.checked_sub(b.live_bytes).ok_or("E_RESOURCE_EXHAUSTED: Creator variant memory")?;
    let work=b.max_work.saturating_sub(b.work);
    if available==0||work==0{return Ok(Err("E_RESOURCE_EXHAUSTED: Creator variant verification".into()))}
    let limits=crate::operative::Limits{work,memory_bytes:available,output_bytes:available,read_bytes:0,branches:work,depth:128};
    let mut verification=crate::operative::Budget::new(limits,c);
    let result=f(&mut verification);
    b.charge(verification.work,c)?;
    if c.load(Ordering::Relaxed){return Err("E_CANCELLED".into())}
    Ok(match result{Ok(value)=>Ok(value),Err(error)=>Err(error.to_string())})
}
// The exact native resolver normally receives materialized IDs. E09 is still
// upstream of that step: project local IDs bijectively and retain owner data.
// This diagnostic neither allocates canonical identities nor publishes them.
fn lower_local(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    if let Some(("nativeRef",name))=marker(value){return Ok(json!(name))}
    match value{
        Value::Array(a)=>Ok(Value::Array(a.iter().map(|v|lower_local(v,b,c)).collect::<Result<Vec<_>>>()?)),
        Value::Object(m)=>Ok(Value::Object(m.iter().map(|(k,v)|Ok((k.clone(),lower_local(v,b,c)?))).collect::<Result<serde_json::Map<String,Value>>>()?)),
        _=>Ok(value.clone()),
    }
}
/// Source-bound deterministic enactment of heavy atom hierarchy on an
/// already exact learned flat Theme molecule. The same independently
/// retained source check is used by subsequent normal usability diagnosis.
pub(crate) fn materialize_theme_molecules(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    materialize_theme_molecule_policy(candidate,context,false,b,c)
}
pub(crate) fn materialize_theme_molecules_elaboration(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    materialize_theme_molecule_policy(candidate,context,true,b,c)
}
fn materialize_theme_molecule_policy(candidate:&mut Value,context:&Value,elaboration:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K03"{return Ok(Value::Null);}
    let Some(source)=frozen(context,b,c)?else{return Ok(Value::Null);};
    if source.plan["interpretation"]["molecularConstruction"].is_null(){return Ok(Value::Null);}
    let Some(versions)=candidate["data"]["theme"]["versions"].as_object_mut()else{return Ok(Value::Null);};
    let mut applied=Vec::new();
    for(id,version)in versions{
        b.charge(1,c)?;
        let result=verify(b,c,|meter|if elaboration&&source.plan["interpretationTask"]["objective"]=="distinct-coherent-inter-atom-relationships/2"{
            crate::knowledge_native::theme_creation::materialize_authored_molecule_elaboration(
                &version["composition"],&source.plan["selection"],&source.plan["scores"],&source.plan["interpretation"],meter)
        }else{crate::knowledge_native::theme_creation::materialize_authored_molecule(
            &version["composition"],&source.plan["selection"],&source.plan["scores"],&source.plan["interpretation"],meter)})?;
        if let Ok(Some(value))=result{
            let extent=crate::native_program::value_bytes(&value,b.max_bytes,0)?;
            b.reserve(extent.checked_add(512).ok_or("E_LIMIT: authored molecular realization")?)?;
            version["composition"]=value;applied.push(id.clone());
        }
    }
    Ok(if applied.is_empty(){Value::Null}else{json!({"state":"source-authored-hierarchy-enacted-on-exact-learned-molecule",
        "sourceRoot":source.root,"versions":applied,"learnedRelationsPreserved":true,
        "artisticQualityVerified":false,"canonicalWrite":false})})
}
/// Native materialization of actual learned scene effect declarations,
/// independent of the exact source-owned scene/effect graph. A decoder's
/// ungrounded declaration never becomes a new source region or quality score.
pub(crate) fn materialize_theme_scene_elaboration(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K03"{return Ok(Value::Null)}
    let Some(source)=frozen(context,b,c)?else{return Ok(Value::Null)};
    if source.plan["interpretationTask"]["objective"]!="distinct-coherent-inter-atom-relationships/2"{return Ok(Value::Null)}
    let Some(versions)=candidate["data"]["theme"]["versions"].as_object_mut()else{return Ok(Value::Null)};
    let mut applied=Vec::new();let mut unresolved=Vec::new();
    for(id,version)in versions{
        b.charge(1,c)?;
        let composition=&version["composition"];
        let contains=|r:&Value|r.get("learnedSceneEffects").is_some();
        let declared=composition["molecule"]["relations"].as_array().is_some_and(|r|r.iter().any(contains))||
            composition["heavyAtoms"].as_object().is_some_and(|m|m.values().any(|g|g["internalRelations"].as_array().is_some_and(|r|r.iter().any(contains))));
        if !declared{continue}
        let result=verify(b,c,|meter|crate::knowledge_native::theme_creation::materialize_learned_scene(composition,&source.plan["selection"],&source.plan["scores"],meter))?;
        match result{
            Ok(Some(value))=>{
                let extent=crate::native_program::value_bytes(&value,b.max_bytes,0)?;
                if b.reserve(extent.checked_add(512).ok_or("E_LIMIT: exact learned scene elaboration")?).is_err(){unresolved.push(json!({"version":id,"state":"actual-resource-pending"}));continue}
                let count=value["learnedSceneRealization"]["effects"].as_object().map_or(0,|v|v.len());
                version["composition"]=value;
                applied.push(json!({"version":id,"actualLearnedSceneEffects":count}));
            },
            Ok(None)=>{},
            Err(reason)=>unresolved.push(json!({"version":id,"state":"unresolved-learned-scene-declaration","reason":reason}))
        }
    }
    Ok(if applied.is_empty()&&unresolved.is_empty(){Value::Null}else{json!({"state":"actual-learned-scene-role-materialization",
        "sourceRoot":source.root,"versions":applied,"unresolved":unresolved,
        "authoredSceneEffectAuthorityUnchanged":true,"sceneExecutionVerified":false,"artisticQualityVerified":false,"canonicalWrite":false})})
}
/// Compare executable meaning rather than labels or digest-only hints. Prior
/// witnesses are captured in the exact frozen request; sibling witnesses are
/// independently computed from actual versions in this candidate. No invented
/// alternate relations or artistic evaluation is introduced.
fn verify_effective_facts(witness:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let operative=&witness["operationalInterpretation"];
    let Some(facts)=operative["effectiveFacts"].as_object()else{return Ok(false)};
    let mut groups=BTreeMap::<&str,BTreeSet<&str>>::new();
    b.with_live_scope(|b|{
        for (key,value) in facts{
            let Some((kind,hash))=key.split_once(':')else{return Ok(false)};
            let domain=match kind{"strict"=>"theme-effective-strict-order/2","direct"|"authored"|"effect"=>"theme-operative-relation-fact/2",_=>return Ok(false)};
            if crate::operative::digest_metered(domain,value,&mut|n|b.charge(n,c))?!=hash{return Ok(false)}
            b.reserve(key.len()as u64+256)?;
            groups.entry(kind).or_default().insert(hash);
        }
        let empty=BTreeSet::<&str>::new();
        let roster=json!({"strictClosure":groups.get("strict").unwrap_or(&empty),"directRelations":groups.get("direct").unwrap_or(&empty),
            "authoredMeanings":groups.get("authored").unwrap_or(&empty),"sceneEffects":groups.get("effect").unwrap_or(&empty)});
        Ok(operative["effectiveMeaningDigest"]==crate::operative::digest_metered("theme-operative-interpretation/2",&roster,&mut|n|b.charge(n,c))?)
    })
}
fn operative_alternative(current:&Value,prior:&[(&str,&Value)],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(facts)=current["operationalInterpretation"]["effectiveFacts"].as_object()else{return Ok(Value::Null)};
    let digest=&current["operationalInterpretation"]["effectiveMeaningDigest"];
    let mut duplicates=Vec::new();let mut nearest=None;let mut nearest_distance=usize::MAX;
    let mut comparable=0usize;
    for (address,witness) in prior{
        b.charge(1,c)?;
        let Some(previous)=witness["operationalInterpretation"]["effectiveFacts"].as_object()else{continue};
        if witness["operationalInterpretation"]["strictOrderClosureComplete"]!=true||
            witness["operationalInterpretation"]["operationalCoherent"]!=true||!verify_effective_facts(witness,b,c)?{continue}
        comparable+=1;
        b.charge((facts.len()+previous.len())as u64+1,c)?;
        let added=facts.keys().filter(|key|!previous.contains_key(*key)).count();
        let removed=previous.keys().filter(|key|!facts.contains_key(*key)).count();
        let distance=added.checked_add(removed).ok_or("E_LIMIT: Theme alternative fact distance")?;
        if digest==&witness["operationalInterpretation"]["effectiveMeaningDigest"]&&distance==0{
            b.reserve(address.len()as u64+128)?;duplicates.push(*address);
        }
        if distance<nearest_distance{nearest_distance=distance;nearest=Some((*address,previous));}
    }
    let mut delta=Value::Null;
    if let Some((address,previous))=nearest{
        let mut added=serde_json::Map::new();let mut removed=serde_json::Map::new();
        for (key,value) in facts.iter().filter(|(k,_)|!previous.contains_key(*k)){
            let size=crate::native_program::value_bytes(value,b.max_bytes,0)?;
            b.reserve(size.checked_add(key.len()as u64+512).ok_or("E_LIMIT: alternative fact addition")?)?;added.insert(key.clone(),value.clone());
        }
        for (key,value) in previous.iter().filter(|(k,_)|!facts.contains_key(*k)){
            let size=crate::native_program::value_bytes(value,b.max_bytes,0)?;
            b.reserve(size.checked_add(key.len()as u64+512).ok_or("E_LIMIT: alternative fact removal")?)?;removed.insert(key.clone(),value.clone());
        }
        delta=json!({"comparedWith":address,"changedFactCount":nearest_distance,"introduced":added,"omitted":removed});
    }
    Ok(json!({"schema":"asterion.theme-effective-alternative-comparison/1","comparablePriorCount":comparable,"unverifiedPriorCount":prior.len()-comparable,
        "duplicateAddresses":duplicates,"closestEffectiveDelta":delta,"artisticQualityVerified":false}))
}
fn theme(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut out=Vec::new();
    if candidate["derivative"]!="K03"{return Ok(out)}
    let frozen=frozen(context,b,c)?;
    let extent=crate::native_program::value_bytes(&candidate["data"]["theme"],b.max_bytes,0)?;
    let content_extent=crate::native_program::value_bytes(&candidate["content"],b.max_bytes,0)?;
    b.reserve(extent.checked_add(content_extent).ok_or("E_LIMIT: local Theme projection")?)?;
    let projected=lower_local(&candidate["data"]["theme"],b,c)?;
    let snapshot=json!({"content":lower_local(&candidate["content"],b,c)?});
    let theme=&projected;
    let mut versions=Vec::new();
    if let Some(m)=theme["versions"].as_object(){versions.extend(m.iter().map(|(id,v)|(id.as_str(),v)));}
    else if let Some(a)=theme["versions"].as_array(){for row in a{if let Some(id)=row["id"].as_str(){versions.push((id,row));}}}
    if let Some(source)=frozen.as_ref(){
        let usable=!versions.is_empty();
        add(&mut out,claim("/data/theme/versions","theme","has-realization","frozen-owner-selection",Some(source.root),
            if usable{"supported"}else{"contradicted"},"exact-frozen-theme-selection",json!({"versions":versions.len(),
                "selectedMethodology":source.plan["selection"]["methodology"],"methodologySha256":source.plan["methodologySha256"],
                "selectionDigest":source.plan["selectionDigest"]})),b,c)?;
    }
    let mut sibling_witnesses=BTreeMap::<String,Value>::new();
    for(id,version)in versions{
        b.charge(1,c)?;let path=pointer("/data/theme/versions",id);
        if let Some(source)=frozen.as_ref(){
            let selection=&source.plan["selection"];let expected=&selection["atoms"];
            let composition=&version["composition"];
            let check=verify(b,c,|meter|crate::knowledge_native::theme_creation::validate_frozen(composition,selection,&source.plan["scores"],meter))?;
            let state=match &check{Ok(())=>"supported",Err(e)if technical(e)=>"unresolved",Err(_)=>"contradicted"};
            let expected=expected.as_object().expect("verified frozen atom map");
            let actual=composition["atoms"].as_object();
            let missing=expected.keys().filter(|key|actual.is_none_or(|a|!a.contains_key(*key))).collect::<Vec<_>>();
            let changed=expected.iter().filter(|(key,value)|actual.and_then(|m|m.get(*key)).is_some_and(|v|v!=*value)).map(|(k,_)|k).collect::<Vec<_>>();
            let foreign=actual.into_iter().flat_map(|m|m.keys()).filter(|key|!expected.contains_key(*key)).collect::<Vec<_>>();
            add(&mut out,claim(&pointer(&path,"composition"),id,"preserves-frozen-molecular-selection","owner-K02-atom-roster",Some(source.root),
                state,"exact-frozen-theme-selection",json!({"nativeValidatorError":check.err(),"missingAtoms":missing,
                    "changedAtoms":changed,"foreignAtoms":foreign,"ownerScoresPreserved":composition["scores"]==source.plan["scores"],
                    "selectionDigest":source.plan["selectionDigest"],"methodology":selection["methodology"]})),b,c)?;
            if source.plan["interpretation"].is_object(){
                let witness=verify(b,c,|meter|crate::knowledge_native::theme_creation::interpretation_witness(
                    composition,&source.plan["interpretation"],meter))?;
                let authored=source.plan["interpretation"]["state"]=="authored-relational-construction";
                let objective=source.plan["interpretationTask"]["objective"].as_str();
                let requested_distinct=matches!(objective,Some("distinct-coherent-inter-atom-relationships"|"distinct-coherent-inter-atom-relationships/2"));
                let policy=source.plan["interpretation"]["operationalClosurePolicy"].as_str();
                let explanatory=policy==Some("strict-ordered-effects/3");
                let operational=matches!(policy,Some("strict-ordered-effects/2"|"strict-ordered-effects/3"));
                let semantic_signature=|v:&Value|v["operationalInterpretation"]["effectiveMeaningDigest"].as_str().map(str::to_owned);
                let repeated=|v:&Value|source.plan["previousRealizedInterpretations"].as_array().into_iter().flatten().any(|earlier|{
                    if operational&&semantic_signature(v).is_some()&&semantic_signature(earlier).is_some(){
                        semantic_signature(v)==semantic_signature(earlier)
                    }else if v["authoredInterpretationPreserved"]==true&&earlier["authoredInterpretationPreserved"]==true{
                        v["authoredRelationshipDigest"]==earlier["authoredRelationshipDigest"]
                    }else{v["structuralDigest"]==earlier["structuralDigest"]}
                });
                let comparison=if explanatory&&requested_distinct{
                    if let Ok(v)=&witness{
                        let names=source.plan["previousRealizedInterpretations"].as_array().into_iter().flatten().enumerate()
                            .map(|(i,_)|format!("prior/{i}")).collect::<Vec<_>>();
                        let mut prior=names.iter().map(String::as_str).zip(source.plan["previousRealizedInterpretations"].as_array().into_iter().flatten()).collect::<Vec<_>>();
                        prior.extend(sibling_witnesses.iter().map(|(id,v)|(id.as_str(),v)));
                        operative_alternative(v,&prior,b,c)?
                    }else{Value::Null}
                }else{Value::Null};
                let sibling_duplicate=comparison["duplicateAddresses"].as_array().is_some_and(|r|!r.is_empty());
                let state=match &witness{
                    Ok(v)if operational&&v["operationalInterpretation"]["operationalCoherent"]==false=>"contradicted",
                    Ok(v)if authored&&v["authoredInterpretationPreserved"]!=true=>"contradicted",
                    Ok(v)if (authored||requested_distinct)&&v["connected"]!=true=>"contradicted",
                    Ok(v)if requested_distinct&&operational&&(v["operationalInterpretation"]["strictOrderClosureComplete"]!=true||semantic_signature(v).is_none())=>"unresolved",
                    Ok(_)if explanatory&&requested_distinct&&comparison["unverifiedPriorCount"].as_u64().unwrap_or(0)>0&&!sibling_duplicate=>"unresolved",
                    Ok(v)if requested_distinct&&(v["distinctInterAtomRelations"].as_u64().unwrap_or(0)==0||repeated(v)||sibling_duplicate)=>"contradicted",
                    Ok(_)=>"supported",Err(e)if technical(e)=>"unresolved",Err(_)if authored||requested_distinct=>"contradicted",_=>"unresolved"};
                let detail=match witness{Ok(mut v)=>{
                    v["repeatsPriorRealization"]=json!(repeated(&v)||sibling_duplicate);
                    if comparison.is_object(){
                        v["effectiveAlternativeComparison"]=comparison;
                        if state=="supported"{
                            let size=crate::native_program::value_bytes(&v,b.max_bytes,0)?;
                            b.reserve(size.checked_add(path.len()as u64+512).ok_or("E_LIMIT: sibling Theme witness")?)?;
                            sibling_witnesses.insert(path.clone(),v.clone());
                        }
                    }v},Err(error)=>json!({"nativeWitnessError":error,
                    "expectedRelationshipDigest":source.plan["interpretation"]["relationshipDigest"],"artisticQualityVerified":false})};
                add(&mut out,claim(&pointer(&path,"composition"),id,"realizes-selected-K02-interpretation","selected-typed-role-graph",Some(source.root),
                    state,"exact-frozen-theme-selection",detail),b,c)?;
            }
        }
        // A proposal version is exercised through the real native inheritance
        // engine. Unknown applicability is not a contradiction or an excuse
        // to discard a local specialization; definite conflicts are measured.
        let resolved=verify(b,c,|meter|crate::derivatives::resolve_theme_data_bounded(&snapshot,theme,id,meter))?;
        let (state,detail)=match resolved{
            Ok(mut view)=>{
                let bytes=crate::native_program::value_bytes(&view,b.max_bytes,0)?;
                b.reserve(bytes)?;
                let conflicts=match view["conflicts"].take(){Value::Array(a)=>a,_=>vec![]};
                let definite=conflicts.iter().filter(|r|r["code"]!="E_UNKNOWN_APPLICABILITY").count();
                let unknown=conflicts.len()-definite;
                let detail=json!({"actualResolutionState":view["state"],
                    "definiteConflicts":definite,"unknownApplicability":unknown,"conflicts":conflicts,
                    "resolvedRules":view["rules"].as_object().map_or(0,|v|v.len()),
                    "resolvedSystems":view["systems"].as_object().map_or(0,|v|v.len()),
                    "resolvedRelations":view["relations"].as_object().map_or(0,|v|v.len()),
                    "artisticQualityVerified":false});
                drop(view);b.release(bytes);
                (if definite>0{"contradicted"}else{"supported"},detail)
            },
            Err(error)=>(if technical(&error){"unresolved"}else{"contradicted"},json!({"nativeResolverError":error,"artisticQualityVerified":false})),
        };
        add(&mut out,claim(&path,id,"no-definite-native-variant-conflict","native-Theme-resolution",
            frozen.as_ref().map(|f|f.root),state,"native-theme-version-resolution",detail),b,c)?;
    }
    Ok(out)
}
// Actual acquired K03 frontier selection. Never generate a relationship
// here: each retained row is a complete model decode independently
// grounded by the same native inheritance, frozen-atom and effect resolver.
// Choose by observed diversity from the *closest* retained interpretation,
// not by number of relation names, extra nodes, or textual decoration.
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Distance{difference:u64,union:u64}
impl Distance{
    fn cmp(self,z:Self)->std::cmp::Ordering{((self.difference as u128)*(z.union as u128)).cmp(&((z.difference as u128)*(self.union as u128)))}
}
fn difference(a:&serde_json::Map<String,Value>,z:&serde_json::Map<String,Value>,kind:Option<&str>,b:&mut Budget,c:&AtomicBool)->Result<Distance>{
    let mut common=0u64;let mut both=0u64;
    for key in a.keys().filter(|v|kind.is_none_or(|k|v.starts_with(k))){
        b.charge(1,c)?;both+=1;if z.contains_key(key){common+=1;}
    }
    for key in z.keys().filter(|v|kind.is_none_or(|k|v.starts_with(k))){b.charge(1,c)?;both+=1;}
    Ok(Distance{difference:both-2*common,union:(both-common).max(1)})
}
#[derive(Clone)]
struct FrontierChoice{index:usize,all:Distance,scene:Distance,unresolved:u64,likelihood:Option<f64>}
impl FrontierChoice{
    fn cmp(&self,z:&Self)->std::cmp::Ordering{
        self.all.cmp(z.all).then_with(||self.scene.cmp(z.scene)).then_with(||z.unresolved.cmp(&self.unresolved))
            .then_with(||match(self.likelihood,z.likelihood){(Some(a),Some(b))=>a.total_cmp(&b),_=>std::cmp::Ordering::Equal})
    }
}
pub(crate) fn select_theme_frontier(grounded:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(frozen)=frozen(context,b,c)?else{return Ok(grounded.clone())};
    let plan=frozen.plan;
    // Only an explicitly selected diverse Theme draft opts into measured
    // alternative choice. Ordinary deterministic Knowledge remains exact.
    if grounded["complete"]!=true||plan["interpretationTask"]["objective"]!="distinct-coherent-inter-atom-relationships/2"||
        plan["interpretation"]["operationalClosurePolicy"]!="strict-ordered-effects/3"{return Ok(grounded.clone())}
    let Some(rows)=grounded["values"].as_array().filter(|r|r.len()>1)else{return Ok(grounded.clone())};
    let mut earlier=Vec::new();
    for prior in plan["previousRealizedInterpretations"].as_array().into_iter().flatten(){
        if prior["operationalInterpretation"]["operationalCoherent"]!=true||prior["operationalInterpretation"]["strictOrderClosureComplete"]!=true||
            !verify_effective_facts(prior,b,c)?{return Ok(grounded.clone())}
        let Some(facts)=prior["operationalInterpretation"]["effectiveFacts"].as_object()else{return Ok(grounded.clone())};
        earlier.push(facts);
    }
    let mut choices=Vec::new();
    for(index,row)in rows.iter().enumerate(){
        b.charge(1,c)?;
        let report=&row["sourceGrounding"];
        if report["contradicted"].as_u64()!=Some(0)||report["conflicting"].as_u64()!=Some(0){continue}
        let Some(claims)=report["claims"].as_array()else{continue};
        let candidate=match b.with_live_scope(|b|{
            let bytes=crate::native_program::value_bytes(&row["value"],b.max_bytes,0)?;
            b.reserve(bytes.checked_mul(3).ok_or("E_LIMIT: learned Theme candidate")?)?;
            let tree=crate::owned_decode::creator_tree::materialize_proposal(&row["value"])?;
            let theme=&tree["data"]["theme"];
            let Some(versions)=theme["versions"].as_object().filter(|v|!v.is_empty())else{return Ok(None)};
            let id=theme["defaultVersion"].as_str().filter(|id|versions.contains_key(*id)).unwrap_or_else(||versions.keys().next().unwrap());
            let address=pointer("/data/theme/versions",id);
            let composition=pointer(&address,"composition");
            let supports=|path:&str,predicate:&str|claims.iter().find(|x|x["path"]==path&&x["predicate"]==predicate&&x["state"]=="supported"&&x["sourceRoot"]==frozen.root);
            // Every retained version must preserve the exact owner roster,
            // actual authored relations and independent resolver. No
            // count-based aesthetic acceptance is substituted.
            for key in versions.keys(){
                let path=pointer("/data/theme/versions",key);let cmp=pointer(&path,"composition");
                if supports(&cmp,"preserves-frozen-molecular-selection").is_none()||
                    supports(&cmp,"realizes-selected-K02-interpretation").is_none()||
                    supports(&path,"no-definite-native-variant-conflict").is_none(){return Ok(None)}
            }
            let Some(witness)=supports(&composition,"realizes-selected-K02-interpretation").map(|x|&x["observations"][0]["actual"])else{return Ok(None)};
            if witness["connected"]!=true||witness["operationalInterpretation"]["strictOrderClosureComplete"]!=true||
                witness["operationalInterpretation"]["operationalCoherent"]!=true||!verify_effective_facts(witness,b,c)?{return Ok(None)}
            let Some(facts)=witness["operationalInterpretation"]["effectiveFacts"].as_object().filter(|r|!r.is_empty())else{return Ok(None)};
            let mut nearest=None::<Distance>;let mut scene=None::<Distance>;
            for prior in &earlier{
                let oper=difference(facts,prior,None,b,c)?;
                let effect=difference(facts,prior,Some("effect:"),b,c)?;
                if oper.difference==0{return Ok(None)}
                if nearest.is_none_or(|d|oper.cmp(d).is_lt()){nearest=Some(oper);}
                if scene.is_none_or(|d|effect.cmp(d).is_lt()){scene=Some(effect);}
            }
            Ok(Some(FrontierChoice{index,all:nearest.unwrap_or(Distance{difference:0,union:1}),
                scene:scene.unwrap_or(Distance{difference:0,union:1}),unresolved:report["unresolved"].as_u64().unwrap_or(u64::MAX),
                likelihood:if row["likelihoodAppliesToRawLearnedTreeOnly"]==true&&row["sourceRepairTeaching"]["fullEquivalent"]!=true{None}else{row["log_probability"].as_f64().filter(|v|v.is_finite())}}))
        }){Ok(v)=>v,Err(e)if technical(&e.to_string())=>return Ok(grounded.clone()),Err(_)=>continue};
        if let Some(candidate)=candidate{choices.push(candidate);}
    }
    choices.sort_by(|a,z|z.cmp(a));
    let Some(winner)=choices.first()else{return Ok(grounded.clone())};
    if choices.get(1).is_some_and(|z|winner.cmp(z).is_eq()){return Ok(grounded.clone())}
    let mut selected=rows[winner.index].clone();
    let report=json!({"schema":"asterion.creator-learned-theme-frontier/1","completeCandidatesFromActualDecoder":rows.len(),"selectedScopedReconstruction":selected["likelihoodAppliesToRawLearnedTreeOnly"]==true&&selected["sourceRepairTeaching"]["fullEquivalent"]!=true,
        "coherentDistinctAlternatives":choices.len(),"selectedActualDecoderIndex":winner.index,
        "nearestOperationalDifference":[winner.all.difference,winner.all.union],"nearestSceneEffectDifference":[winner.scene.difference,winner.scene.union],
        "priorInterpretationsCompared":earlier.len(),"actualFrozenAtomsAndScoresPreserved":true,
        "actualInheritanceChecked":true,"measuredEffectiveRelationMeaning":true,"sceneRenderQualityVerified":false,
        "learnedProbabilityOnlyFinalTieBreaker":true,"independentlyAccepted":false});
    // Publishing and teaching still use the exact selected model row,
    // including its actual original tokens, raw tree and decoder context.
    selected["learnedThemeFrontier"]=report;
    let mut out=grounded.clone();
    out["bounded_search"]["sourceGrounding"]=selected["sourceGrounding"].clone();
    out["values"]=json!([selected]);
    out["bounded_search"]["completeLearnedAlternativeSelection"]=json!(true);
    let bytes=crate::native_program::value_bytes(&out,b.max_bytes,0)?;
    b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: learned Theme selected frontier")?)?;
    Ok(out)
}

/// Localise definite native Theme inheritance failures to exact independent
/// fields, so one bad refinement no longer blocks correction of another
/// within the same version. Every case invokes the existing authoritative
/// native permits evaluator, not a second approximation of its rules.
pub(crate) fn refinement_readback(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    if candidate["derivative"]!="K03"{return Ok(vec![])}
    let captured=frozen(context,b,c)?;
    let raw=&candidate["data"]["theme"];
    let projected=lower_local(raw,b,c)?;
    let Some(versions)=raw["versions"].as_object()else{return Ok(vec![])};
    let Some(shared)=projected["shared"]["rules"].as_object()else{return Ok(vec![])};
    let mut out=Vec::new();
    for(id,version)in versions{
        let Some(refinements)=version["delta"]["refinements"].as_object()else{continue};
        let base=pointer("/data/theme/versions",id);
        let snapshot=json!({"content":lower_local(&candidate["content"],b,c)?});
        let view=match verify(b,c,|meter|crate::derivatives::resolve_theme_data_bounded(&snapshot,&projected,id,meter))?{
            Ok(v)=>v,Err(_)=>continue
        };
        b.reserve(crate::native_program::value_bytes(&view,b.max_bytes,0)?)?;
        for(rule_id,local) in refinements{
            b.charge(1,c)?;
            let Some(rule)=shared.get(rule_id)else{continue};
            let exact=&projected["versions"][id]["delta"]["refinements"][rule_id];
            if exact!=local{continue}
            // If shared inheritance itself cannot resolve, a particular
            // local field is not independently established as the cause.
            if !matches!(verify(b,c,|meter|crate::derivatives::theme_refinement_probe(rule,&json!({}),meter))?,Ok(true)){continue}
            let prefix=pointer(&format!("{base}/delta/refinements"),rule_id);
            let mut fields=Vec::<(String,Value)>::new();
            for field in ["value","roles","obligation","scope","dependencies","verification","authority"]{
                if let Some(v)=local.get(field){fields.push((pointer(&prefix,field),json!({(field):v})));}
            }
            for(name,v)in local["parameters"].as_object().into_iter().flatten(){
                fields.push((pointer(&format!("{prefix}/parameters"),name),json!({"parameters":{(name):v}})));
            }
            // Only fields actually exercised by whole-version resolver
            // are eligible. Unknown applicability is not a failure.
            let active=view["rules"].get(rule_id).is_some()||
                view["conflicts"].as_array().is_some_and(|r|r.iter().any(|v|v["rule"]==rule_id.as_str()&&v["code"]=="E_ILLEGAL_REFINEMENT"));
            if !active{continue}
            let authority=crate::operative::digest_metered("creator-native-shared-theme-refinement/1",rule,&mut|n|b.charge(n,c))?;
            for(path,field)in fields{
                let result=verify(b,c,|meter|crate::derivatives::theme_refinement_probe(rule,&field,meter))?;
                let state=match &result{Ok(true)=>"supported",Ok(false)=>"contradicted",
                    Err(e)if e.starts_with("E_TYPE")||e.starts_with("E_RANGE")=>"contradicted",Err(_)=>"unresolved"};
                add(&mut out,claim(&path,id,"permits-native-local-refinement",rule_id,captured.as_ref().map(|f|f.root),state,
                    "exact-native-theme-refinement-field",json!({"sharedRuleDigest":authority,"sharedRule":rule,
                        "actualLocalProjection":field,"nativeResult":result.ok(),"directFieldProbe":true,
                        "canonicalTruth":false})),b,c)?;
            }
        }
    }
    Ok(out)
}

pub(crate) fn diagnose(candidate:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let mut result=bindings(candidate,context,b,c)?;
    result.extend(theme(candidate,context,b,c)?);
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]
    fn captured_program_contract_selects_compatible_cross_knowledge_binding(){
        let contract=json!({"inputs":{"temperature":"number"},"outputs":{"value":"number"},"effects":[]});
        let wrong=json!({"inputs":{"temperature":"text"},"outputs":{"value":"number"},"effects":[]});
        let context=json!({"fittedKnowledge":{"K04-wrong":{"program":{},"contract":wrong},"K04-compatible":{"program":{},"contract":contract}}});
        let mut candidate=json!({"derivative":"K03","mechanisms":[{"kernel":"native.program","program":{"nativeFitProgram":"K04-wrong"},"contract":contract}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let bad=bindings(&candidate,&context,&mut b,&c).unwrap();
        assert_eq!(bad[0]["state"],"contradicted");
        assert_eq!(bad[0]["observations"][0]["actual"]["compatibleCapturedTargets"],json!(["K04-compatible"]));
        candidate["mechanisms"][0]["program"]=json!({"nativeFitProgram":"K04-compatible"});
        let good=bindings(&candidate,&context,&mut b,&c).unwrap();
        assert_eq!(good[0]["state"],"supported");assert_eq!(good[0]["canonicalTruth"],false);
    }
    #[test]
    fn independent_native_theme_inheritance_rejects_illegal_local_refinement(){
        let mut candidate=json!({"derivative":"K03","content":{"theme.identity":[{"nativeRef":"id"}],"theme.representations":[{"nativeRef":"art"}],
            "theme.systems":[{"nativeRef":"sys"}],"theme.relations":[],"theme.versions":[{"nativeRef":"vers"}]},
            "data":{"theme":{"shared":{"rules":{"balance":{"obligation":"mandatory","value":2,"variation":{"mode":"range","minimum":1,"maximum":4}}}},
            "versions":{"v":{"delta":{"refinements":{"balance":{"value":9}},"overrides":{},"additions":{}}}},"systems":{},"relations":{}}}});
        let c=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let bad=theme(&candidate,&json!({}),&mut b,&c).unwrap();
        assert_eq!(bad[0]["state"],"contradicted", "{bad:?}");
        assert!(bad[0]["observations"][0]["actual"]["conflicts"].as_array().unwrap().iter().any(|r|r["code"]=="E_ILLEGAL_REFINEMENT"),"{bad:?}");
        candidate["data"]["theme"]["versions"]["v"]["delta"]["refinements"]["balance"]["value"]=json!(3);
        let good=theme(&candidate,&json!({}),&mut b,&c).unwrap();
        assert_eq!(good[0]["state"],"supported", "{good:?}");
        assert_eq!(good[0]["observations"][0]["actual"]["resolvedRules"],1);
    }
    #[test]
    fn actual_source_bound_theme_enactment_groups_only_the_exact_learned_flat_molecule(){
        let c=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let mut meter=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let relation=|kind:&str,a:&str,z:&str,axis:&str|json!({
            "semantic":if axis=="time"{"causal"}else{"spatial"},"type":kind,
            "ports":{"source":{"requires":{"/role":a}},"target":{"requires":{"/role":z}}},
            "orders":[{"axis":axis,"before":"source","after":"target"}]});
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{
            "taxonomy":{"roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","b","c"]}},
                "entries":{"a":{"name":"light","role":"light"},"b":{"name":"wall","role":"support"},"c":{"name":"water","role":"liquid"}}},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","requiredRelations":["mount","shine"],
                "relations":{"mount":relation("mounted","light","support","horizontal"),"shine":relation("illuminates","light","liquid","time")},
                "heavyAtomRules":{"fixture":{"type":"mounted-light-fixture","requiresRelations":["mount"]}}}
        }}});
        let planned=crate::knowledge_native::theme_creation::plan(&snapshot,&json!({"expected":"r1","atomCount":3,"count":1,"seed":5,"scores":{"D":6}}),&mut meter).unwrap();
        let row=&planned["candidates"][0];
        let plan=json!({"schema":"asterion.theme-creation-draft/1","selection":row["selection"],"selectionDigest":row["selectionDigest"],
            "scores":planned["scores"],"interpretation":row["interpretation"]});
        let text=serde_json::to_string(&plan).unwrap();let root=format!("{:x}",Sha256::digest(text.as_bytes()));
        let context=json!({"task":{"objective":{"goals":{"themeCreation":plan}},"evidence":[{"root":root,"sha256":root,"bytes":text.len(),
            "native":{"themeCreation":plan,"observations":[{"selection":{"text":text}}]}}]}});
        let mut candidate=json!({"derivative":"K03","data":{"theme":{"versions":{"v":{"composition":{"atoms":row["selection"]["atoms"],
            "scores":planned["scores"],"heavyAtoms":{},"molecule":{"components":["a","b","c"],"relations":row["interpretation"]["relations"]}}}}}}});
        let before=candidate.clone();
        let mut wrong=context.clone();wrong["task"]["evidence"][0]["sha256"]=json!("unbound");
        assert!(materialize_theme_molecules(&mut candidate,&wrong,&mut b,&c).unwrap().is_null());
        assert_eq!(candidate,before);
        let receipt=materialize_theme_molecules(&mut candidate,&context,&mut b,&c).unwrap();
        assert_eq!(receipt["state"],"source-authored-hierarchy-enacted-on-exact-learned-molecule");
        assert_eq!(receipt["sourceRoot"],root);
        let composition=&candidate["data"]["theme"]["versions"]["v"]["composition"];
        assert_eq!(composition["heavyAtoms"].as_object().unwrap().len(),1);
        assert_eq!(composition["molecule"]["components"].as_array().unwrap().len(),2);
        let witness=crate::knowledge_native::theme_creation::interpretation_witness(composition,&row["interpretation"],&mut meter).unwrap();
        assert_eq!(witness["authoredMolecularConstructionPreserved"],true);
        assert_eq!(receipt["artisticQualityVerified"],false);
    }
    #[test]
    fn frozen_creator_distinctness_uses_effective_constraints_and_corrects_redundant_or_impossible_proposals()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let mut meter=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let selection=json!({"methodology":"fixture-method","atoms":{"a":{"id":"a"},"b":{"id":"b"},"c":{"id":"c"}}});
        let expected=json!({"schema":"asterion.theme-interpretation/1","state":"requires-owned-learned-construction","operationalClosurePolicy":"strict-ordered-effects/2"});
        let relation=|a:&str,z:&str|json!({"type":"above","ports":{"above":a,"below":z}});
        let original=json!({"atoms":selection["atoms"],"heavyAtoms":{},"scores":{"D":3},"molecule":{"components":["a","b","c"],"relations":[relation("a","b"),relation("b","c")]}});
        let prior=crate::knowledge_native::theme_creation::interpretation_witness(&original,&expected,&mut meter)?;
        let plan=json!({"schema":"asterion.theme-creation-draft/1","selection":selection,"selectionDigest":crate::operative::digest("theme-atomic-selection",&selection)?,
            "scores":{"D":3},"interpretation":expected,"interpretationTask":{"objective":"distinct-coherent-inter-atom-relationships/2"},"previousRealizedInterpretations":[prior]});
        let source=serde_json::to_string(&plan)?;let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let context=json!({"task":{"objective":{"goals":{"themeCreation":plan}},"evidence":[{"root":root,"sha256":root,"bytes":source.len(),"native":{"themeCreation":plan,"observations":[{"selection":{"text":source}}]}}]}});
        let mut candidate=json!({"derivative":"K03","content":{"theme.identity":["id"],"theme.representations":["art"],"theme.systems":["sys"],"theme.relations":[],"theme.versions":["vers"]},
            "data":{"theme":{"shared":{"rules":{}},"versions":{"v":{"delta":{"refinements":{},"overrides":{},"additions":{}},"composition":original}},"systems":{},"relations":{}}}});
        let path="/data/theme/versions/v/composition/molecule/relations";
        candidate.pointer_mut(path).unwrap().as_array_mut().unwrap().push(relation("a","c"));
        let result=theme(&candidate,&context,&mut b,&c)?;let claim=result.iter().find(|r|r["predicate"]=="realizes-selected-K02-interpretation").unwrap();
        assert_eq!(claim["state"],"contradicted");assert_eq!(claim["observations"][0]["actual"]["repeatsPriorRealization"],true);
        *candidate.pointer_mut(path).unwrap()=json!([relation("a","b"),relation("c","a")]);
        let result=theme(&candidate,&context,&mut b,&c)?;let claim=result.iter().find(|r|r["predicate"]=="realizes-selected-K02-interpretation").unwrap();
        assert_eq!(claim["state"],"supported");assert_eq!(claim["sourceRoot"],root);
        candidate.pointer_mut(path).unwrap().as_array_mut().unwrap().push(relation("b","c"));
        let result=theme(&candidate,&context,&mut b,&c)?;let claim=result.iter().find(|r|r["predicate"]=="realizes-selected-K02-interpretation").unwrap();
        assert_eq!(claim["state"],"contradicted");assert_eq!(claim["observations"][0]["actual"]["operationalInterpretation"]["strictOrdersConsistent"],false);
        Ok(())
    }
    #[test]
    fn fresh_theme_alternatives_expose_actual_effective_facts_and_repair_siblings()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64*1024*1024,30_000_000);
        let mut meter=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let selection=json!({"methodology":"m","atoms":{"a":{"id":"a"},"b":{"id":"b"},"c":{"id":"c"}}});
        let expected=json!({"schema":"asterion.theme-interpretation/1","state":"requires-owned-learned-construction","operationalClosurePolicy":"strict-ordered-effects/3"});
        let relation=|a:&str,z:&str|json!({"type":"above","ports":{"above":a,"below":z}});
        let composition=|rows:Value|json!({"atoms":selection["atoms"],"heavyAtoms":{},"scores":{"D":3},"molecule":{"components":["a","b","c"],"relations":rows}});
        let old=composition(json!([relation("a","b"),relation("b","c")]));
        let same=composition(json!([relation("a","b"),relation("b","c"),relation("a","c")]));
        let alternative=composition(json!([relation("a","b"),relation("c","a")]));
        let prior=crate::knowledge_native::theme_creation::interpretation_witness(&old,&expected,&mut meter)?;
        let effective=&prior["operationalInterpretation"];
        assert_eq!(effective["effectiveFacts"].as_object().unwrap().len(),3);
        assert!(effective["effectiveFacts"].as_object().unwrap().values().any(|r|r["before"]==json!(["a"])&&r["after"]==json!(["c"])));
        let mut malformed=prior.clone();
        let facts=malformed["operationalInterpretation"]["effectiveFacts"].as_object_mut().unwrap();
        facts.values_mut().next().unwrap()["axis"]=json!("time");
        let comparison=operative_alternative(&prior,&[("forged",&malformed)],&mut b,&c)?;
        assert_eq!(comparison["unverifiedPriorCount"],1);
        assert!(comparison["duplicateAddresses"].as_array().unwrap().is_empty());
        let mut legacy=expected.clone();legacy["operationalClosurePolicy"]=json!("strict-ordered-effects/2");
        let legacy=crate::knowledge_native::theme_creation::interpretation_witness(&old,&legacy,&mut meter)?;
        assert!(legacy["operationalInterpretation"].get("effectiveFacts").is_none());
        assert_eq!(legacy["operationalInterpretation"]["effectiveMeaningDigest"],effective["effectiveMeaningDigest"]);
        let plan=json!({"schema":"asterion.theme-creation-draft/1","selection":selection,"selectionDigest":crate::operative::digest("theme-atomic-selection",&selection)?,
            "scores":{"D":3},"interpretation":expected,"interpretationTask":{"objective":"distinct-coherent-inter-atom-relationships/2"},"previousRealizedInterpretations":[prior]});
        let source=serde_json::to_string(&plan)?;let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let context=json!({"task":{"objective":{"goals":{"themeCreation":plan}},"evidence":[{"root":root,"sha256":root,"bytes":source.len(),"native":{"themeCreation":plan,"observations":[{"selection":{"text":source}}]}}]}});
        let version=|composition:Value|json!({"delta":{"refinements":{},"overrides":{},"additions":{}},"composition":composition});
        let mut candidate=json!({"derivative":"K03","content":{"theme.identity":["id"],"theme.representations":["art"],"theme.systems":["sys"],"theme.relations":[],"theme.versions":["vers"]},
            "data":{"theme":{"shared":{"rules":{}},"versions":{"a":version(alternative.clone()),"b":version(alternative.clone()),"c":version(same)},"systems":{},"relations":{}}}});
        let rows=theme(&candidate,&context,&mut b,&c)?;
        let claim=|id:&str|rows.iter().find(|r|r["predicate"]=="realizes-selected-K02-interpretation"&&r["left"]==id).unwrap();
        assert_eq!(claim("a")["state"],"supported");
        let delta=&claim("a")["observations"][0]["actual"]["effectiveAlternativeComparison"]["closestEffectiveDelta"];
        assert_eq!(delta["changedFactCount"],4);
        assert_eq!(delta["introduced"].as_object().unwrap().len(),2);
        assert_eq!(claim("b")["state"],"contradicted");
        assert_eq!(claim("b")["observations"][0]["actual"]["effectiveAlternativeComparison"]["duplicateAddresses"],json!(["/data/theme/versions/a"]));
        assert_eq!(claim("c")["state"],"contradicted");
        assert_eq!(claim("c")["observations"][0]["actual"]["effectiveAlternativeComparison"]["duplicateAddresses"],json!(["prior/0"]));
        candidate["data"]["theme"]["versions"]["b"]["composition"]=composition(json!([relation("b","a"),relation("c","b")]));
        let corrected=theme(&candidate,&context,&mut b,&c)?;
        assert_eq!(corrected.iter().find(|r|r["predicate"]=="realizes-selected-K02-interpretation"&&r["left"]=="b").unwrap()["state"],"supported");
        Ok(())
    }
    #[test]
    fn complete_learned_frontier_chooses_measured_distinct_theme_not_highest_probability()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,30_000_000);
        let mut meter=crate::operative::Budget::new(crate::operative::Limits::default(),&c);
        let selection=json!({"methodology":"m","atoms":{"a":{"id":"a"},"b":{"id":"b"},"c":{"id":"c"}}});
        let expected=json!({"schema":"asterion.theme-interpretation/1","state":"requires-owned-learned-construction","operationalClosurePolicy":"strict-ordered-effects/3"});
        let relation=|a:&str,z:&str|json!({"type":"above","ports":{"above":a,"below":z}});
        let composition=|rows:Value|json!({"atoms":selection["atoms"],"heavyAtoms":{},"scores":{"D":3},"molecule":{"components":["a","b","c"],"relations":rows}});
        let old=composition(json!([relation("a","b"),relation("b","c")]));
        let prior=crate::knowledge_native::theme_creation::interpretation_witness(&old,&expected,&mut meter)?;
        let plan=json!({"schema":"asterion.theme-creation-draft/1","selection":selection,"selectionDigest":crate::operative::digest("theme-atomic-selection",&selection)?,
            "scores":{"D":3},"interpretation":expected,"interpretationTask":{"objective":"distinct-coherent-inter-atom-relationships/2"},"previousRealizedInterpretations":[prior]});
        let source=serde_json::to_string(&plan)?;let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let context=json!({"task":{"objective":{"goals":{"themeCreation":plan}},"evidence":[{"root":root,"sha256":root,"bytes":source.len(),"native":{"themeCreation":plan,"observations":[{"selection":{"text":source}}]}}]}});
        let mut values=Vec::new();
        for (i,cmp) in [old,composition(json!([relation("c","a"),relation("a","b")])),composition(json!([relation("c","b"),relation("b","a")]))].into_iter().enumerate(){
            let candidate=json!({"assertions":[],"content":{"theme.identity":["id"],"theme.representations":["art"],"theme.systems":["sys"],"theme.relations":[],"theme.versions":["vers"]},
                "derivative":"K03","data":{"theme":{"shared":{"rules":{}},"versions":{"v":{"delta":{"refinements":{},"overrides":{},"additions":{}},"composition":cmp}},"systems":{},"relations":{}}},
                "discovery":{},"exports":{},"mechanisms":[],"objects":[],"operations":{},"relations":[],"uncertainty":[]});
            let claims=theme(&candidate,&context,&mut b,&c)?;
            let report=json!({"contradicted":claims.iter().filter(|r|r["state"]=="contradicted").count(),"conflicting":0,
                "unresolved":claims.iter().filter(|r|r["state"]=="unresolved").count(),"claims":claims});
            values.push(json!({"value":crate::owned_decode::creator_tree::type_proposal(&candidate)?,"log_probability":-(i as f64)-1.,
                "tokens":[i],"sourceGrounding":report}));
        }
        let frontier=json!({"complete":true,"values":values,"bounded_search":{}});
        let selected=select_theme_frontier(&frontier,&context,&mut b,&c)?;
        assert_eq!(selected["values"].as_array().unwrap().len(),1);
        assert_eq!(selected["values"][0]["tokens"],json!([2]));
        assert_eq!(selected["values"][0]["value"],frontier["values"][2]["value"]);
        assert_eq!(selected["values"][0]["learnedThemeFrontier"]["coherentDistinctAlternatives"],2);
        Ok(())
    }
    #[test]
    fn byte_exact_frozen_k02_atoms_and_owner_scores_are_independently_recovered(){
        let c=AtomicBool::new(false);let mut b=Budget::new(32*1024*1024,10_000_000);
        let selection=json!({"methodology":"fixture-method","atoms":{"a":{"id":"a"},"b":{"id":"b"}}});
        let plan=json!({"schema":"asterion.theme-creation-draft/1","selection":selection,"selectionDigest":crate::operative::digest("theme-atomic-selection",&selection).unwrap(),"scores":{"D":3}});
        let source=serde_json::to_string(&plan).unwrap();let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let context=json!({"task":{"objective":{"goals":{"themeCreation":plan}},"evidence":[{"root":root,"sha256":root,"bytes":source.len(),"native":{"themeCreation":plan,"observations":[{"selection":{"text":source}}]}}]}});
        let mut candidate=json!({"derivative":"K03","content":{"theme.identity":["id"],"theme.representations":["art"],"theme.systems":["sys"],"theme.relations":[],"theme.versions":["vers"]},"data":{"theme":{"shared":{"rules":{}},"versions":{"v":{"delta":{"refinements":{},"overrides":{},"additions":{}},"composition":{"atoms":{"a":{"id":"a"}},"molecule":{"components":["a"]},"scores":{"D":7}}}},"systems":{},"relations":{}}}});
        let bad=theme(&candidate,&context,&mut b,&c).unwrap();
        assert_eq!(bad[1]["state"],"contradicted");assert_eq!(bad[1]["observations"][0]["actual"]["missingAtoms"],json!(["b"]));
        assert_eq!(bad[1]["observations"][0]["actual"]["ownerScoresPreserved"],false);
        let composition=&mut candidate["data"]["theme"]["versions"]["v"]["composition"];
        composition["atoms"]=selection["atoms"].clone();composition["molecule"]["components"]=json!(["a","b"]);composition["scores"]=plan["scores"].clone();
        let good=theme(&candidate,&context,&mut b,&c).unwrap();assert_eq!(good[1]["state"],"supported");
        assert_eq!(good[1]["sourceRoot"],root);
    }

}
