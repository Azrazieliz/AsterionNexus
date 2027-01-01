//! Iterative E09 correction of exact independently diagnosed source
//! discrepancies. The learned decoder supplies the replacement; all other
//! original proposal bytes remain unchanged. Full domain source grounding
//! evaluates the splice under the complete original context.
use crate::{owned_inference::Budget,owned_decode::{self,creator_tree},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
use super::creator_grounding as grounding;

fn retained(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let bytes=crate::native_program::value_bytes(v,b.max_bytes,0)?;
    b.reserve(bytes.checked_add(256).ok_or("E_LIMIT: local Creator repair memory")?)?;b.charge(bytes.div_ceil(8)+1,c)
}
fn digest(domain:&str,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    crate::operative::digest_metered(domain,v,&mut|n|b.charge(n,c))
}
fn escaped(s:&str)->String{s.replace('~',"~0").replace('/',"~1")}
fn raw(row:&Value)->&Value{row.get("preEnactmentTree").unwrap_or(&row["value"])}
fn one(result:&Value)->Option<&Value>{
    if result["complete"]!=true{return None}
    result["values"].as_array().filter(|v|v.len()==1).map(|v|&v[0])
}
fn count(context:&Value,tokenizer:&Value,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    b.with_live_scope(|b|{
        let n=crate::native_program::value_bytes(context,b.max_bytes,0)?;
        b.reserve(n.checked_mul(8).ok_or("E_LIMIT: exact corrective context tokenization")?)?;
        Ok(owned_decode::literal_observed_tokens(&serde_json::to_vec(context)?,tokenizer,b,c)?.len())
    })
}
fn id(claim:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    digest("creator-local-source-repair-address/1",&json!({"path":claim["path"],"sourceRoot":claim["sourceRoot"],
        "left":claim["left"],"right":claim["right"],"metric":claim["metric"],
        "association":claim["observations"][0]["association"]}),b,c)
}
#[derive(Clone)]
struct Patch{path:String,owner:Option<(String,String)>,missing:bool,remove:bool}
fn child(path:&str,key:&str)->String{format!("{path}/{}",escaped(key))}
fn patches(candidate:&Value,claim:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Patch>>{
    patches_policy(candidate,claim,false,b,c)
}
fn theme_probe(shared:&Value,local:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<bool>>{
    let available=b.max_bytes.checked_sub(b.live_bytes).ok_or("E_RESOURCE: native inheritance probe workspace")?;
    let work=b.max_work.saturating_sub(b.work);
    let limits=crate::operative::Limits{work,memory_bytes:available,output_bytes:available,read_bytes:0,branches:work,depth:128};
    let mut meter=crate::operative::Budget::new(limits,c);
    let result=crate::derivatives::theme_refinement_probe(shared,local,&mut meter);
    b.charge(meter.work,c)?;
    if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED".into())}
    match result{
        Ok(v)=>Ok(Some(v)),
        // Definite malformed local value under the same known rule is a
        // repairable field; resource/unsupported meaning is not.
        Err(e)if e.to_string().starts_with("E_TYPE")||e.to_string().starts_with("E_RANGE")=>Ok(Some(false)),
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_RESOURCE","E_BUDGET","E_LIMIT","E_UNSUPPORTED"].iter().any(|p|e.to_string().starts_with(p))=>Ok(None),
        Err(e)=>Err(e)
    }
}
fn patches_policy(candidate:&Value,claim:&Value,operational:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Patch>>{
    let Some(path)=claim["path"].as_str().filter(|p|p.starts_with("/data/")||p.starts_with("/relations/")||p.starts_with("/mechanisms/"))else{return Ok(vec![])};
    let Some(value)=candidate.pointer(path)else{return Ok(vec![])};
    let association=claim["observations"][0]["association"].as_str().unwrap_or("");
    let fields=match association{
        "exact-region-reference"|"exact-acoustic-interval-reference"|"exact-text-source-window-reference"=>
            ["predicate","relationship","relation"].into_iter().filter(|k|value.get(*k).is_some()).collect::<Vec<_>>(),
        "exact-acquired-joint-representation"=>["jointFields","bindingDigest"].into_iter().filter(|k|value.get(*k).is_some()).collect(),
        "exact-acquired-cross-original-representation"=>vec!["literal"],
        "exact-acquired-cross-modal-projection-representation"=>vec!["comparison"],
        "exact-catalog-binding"|"exact-catalog-program-contract"=>{
            // One exact catalog marker, not an entire mechanism or contract.
            if value.as_object().is_some_and(|m|m.len()==1){return Ok(vec![Patch{path:path.into(),owner:None,missing:false,remove:false}])}return Ok(vec![])
        },
        "exact-acquired-artist-pulse-representation" if operational=>{
            // The same measured original and lag remain fixed. Update
            // values which the existing native temporal readback disproves,
            // not the rest of the Artist, nor the claimed source identity.
            let reported=&claim["observations"][0]["actual"];
            if !reported.is_object()||value["basis"]!="measured-original-energy-pulse"||
                value["sourceRoot"]!=claim["sourceRoot"]||value["lagBlocks"]!=claim["observations"][0]["requestedLag"]{return Ok(vec![])}
            let mut fields=Vec::new();
            for key in ["intervalSeconds","withheldNormalizedRecurrence"]{
                if key=="withheldNormalizedRecurrence"&&value.get(key).is_none(){continue}
                let Some(expected)=reported[key].as_f64().filter(|v|v.is_finite())else{continue};
                if value[key].as_f64().is_none_or(|v|!v.is_finite()||(v-expected).abs()>1e-12){
                    fields.push(Patch{path:child(path,key),owner:None,missing:value.get(key).is_none(),remove:false});
                }
            }
            return Ok(fields)
        },
        "exact-authored-motion-driver-readback" if operational=>{
            if !path.starts_with("/data/motion/drivers/")||value["basis"]!="finite-linear"||
                value["target"]!=claim["right"]||claim["observations"][0]["actual"]["sameFinitePhysicalScope"]!=true{return Ok(vec![])}
            // Keep the entire identified physical driver scope, operation
            // roster and sibling drivers. Only its demonstrated finite
            // trajectory representation can be replaced by a learned one.
            return Ok(vec![Patch{path:child(path,"segments"),owner:None,missing:value.get("segments").is_none(),remove:false}])
        },
        "exact-native-theme-refinement-field" if operational=>{
            if path.starts_with("/data/theme/versions/")&&path.contains("/delta/refinements/")&&
                claim["observations"][0]["actual"]["directFieldProbe"]==true{
                return Ok(vec![Patch{path:path.into(),owner:None,missing:false,remove:false}])
            }
            return Ok(vec![])
        },
        "native-theme-version-resolution" if operational=>{
            if !path.starts_with("/data/theme/versions/")||!value["delta"]["refinements"].is_object(){return Ok(vec![])}
            let detail=&claim["observations"][0]["actual"];
            let Some(conflicts)=detail["conflicts"].as_array()else{return Ok(vec![])};
            let mut out=BTreeSet::<String>::new();
            for failure in conflicts.iter().filter(|r|r["code"]=="E_ILLEGAL_REFINEMENT"){
                b.charge(1,c)?;
                let Some(id)=failure["rule"].as_str()else{continue};
                let shared=&failure["shared"];let local=&failure["local"];
                let own=&value["delta"]["refinements"][id];
                // A key rewritten by reference lowering cannot be safely
                // spliced back into the raw model tree under this path.
                if local!=own||!shared.is_object()||!local.is_object(){continue}
                if theme_probe(shared,&json!({}),b,c)?!=Some(true){continue}
                let prefix=child(&format!("{path}/delta/refinements"),id);
                for field in ["value","roles","obligation","scope","dependencies","verification","authority"]{
                    let Some(v)=local.get(field)else{continue};
                    if theme_probe(shared,&json!({(field):v}),b,c)?==Some(false){out.insert(child(&prefix,field));}
                }
                for(name,v)in local["parameters"].as_object().into_iter().flatten(){
                    if theme_probe(shared,&json!({"parameters":{(name):v}}),b,c)?==Some(false){
                        out.insert(child(&format!("{prefix}/parameters"),name));
                    }
                }
            }
            return Ok(out.into_iter().map(|path|Patch{path,owner:None,missing:false,remove:false}).collect())
        },
        "exact-native-written-methodology-witness"=>{
            if path!="/data/methodology/writtenPolicy"{return Ok(vec![])}
            let actual=&claim["observations"][0]["actual"];
            let Some(digests)=actual["ruleDigests"].as_object()else{return Ok(vec![])};
            let Some(protected)=actual["protectedNonimplicatedRules"].as_object()else{return Ok(vec![])};
            let Some(rules)=value["rules"].as_array()else{return Ok(vec![])};
            let mut out=Vec::new();
            for(i,rule)in rules.iter().enumerate(){
                b.charge(1,c)?;
                let Some(id)=rule["id"].as_str()else{return Ok(vec![])};
                if digests.get(id).is_some()&&!protected.contains_key(id)&&rule.get("condition").is_some(){
                    // Keep exact author rule identity, kind, source span,
                    // exceptions and all unrelated clauses unchanged.
                    let owner=format!("{path}/rules/{i}");
                    out.push(Patch{path:format!("{owner}/condition"),owner:Some((owner,id.into())),missing:false,remove:false});
                }
            }return Ok(out)
        },
        "exact-frozen-theme-selection"=>{
            // A diagnosed missing/changed/foreign atom can be corrected
            // from that actual learned counterpart; never copy a frozen
            // author atom ourselves or replace the whole composition.
            if !path.ends_with("/composition")||!value["atoms"].is_object(){return Ok(vec![])}
            let detail=&claim["observations"][0]["actual"];
            if claim["predicate"]=="realizes-selected-K02-interpretation"&&
                (detail["repeatsPriorRealization"]==true||detail["operationalInterpretation"]["operationalCoherent"]==false||
                    detail["connected"]==false)&&value["molecule"]["relations"].is_array(){
                // Correct only the independently diagnosed molecular
                // relationship graph. Frozen atom values, scores, authored
                // scene manifest, heavy hierarchy, other versions and
                // mechanisms all remain the incumbent's exact values.
                // The actual native witness rechecks every authored relation.
                return Ok(vec![Patch{path:format!("{path}/molecule/relations"),owner:None,missing:false,remove:false}])
            }
            let mut out=Vec::new();
            for (field,missing,remove) in [("missingAtoms",true,false),("changedAtoms",false,false),("foreignAtoms",false,true)]{
                for id in detail[field].as_array().into_iter().flatten().filter_map(Value::as_str){
                    b.charge(1,c)?;
                    out.push(Patch{path:child(&format!("{path}/atoms"),id),owner:None,missing,remove});
                }
            }return Ok(out)
        },
        _=>return Ok(vec![])
    };
    if matches!(association,"exact-region-reference"|"exact-acoustic-interval-reference"|"exact-text-source-window-reference")&&fields.len()!=1{return Ok(vec![])}
    Ok(fields.into_iter().filter(|k|value.get(*k).is_some()).map(|k|Patch{path:child(path,k),owner:None,missing:false,remove:false}).collect())
}
fn paths_wire(patches:&[Patch])->Value{
    json!(patches.iter().map(|p|json!({"path":p.path,"ownerRule":p.owner,"missing":p.missing,"remove":p.remove})).collect::<Vec<_>>())
}
fn context_for(base:&Value,diagnostic:&Value)->Value{
    let mut value=base.clone();value["task"]["sourceGroundingDiagnostics"]=diagnostic.clone();value
}
pub(super) fn plan(original:&Value,context:&Value,tokenizer:&Value,trained:usize,attempted:&BTreeSet<String>,operational:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(row)=one(original)else{return Ok(Value::Null)};
    b.reserve(crate::native_program::value_bytes(raw(row),b.max_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: local Creator target")?)?;
    let candidate=creator_tree::materialize_proposal(raw(row))?;
    let report=&original["bounded_search"]["sourceGrounding"];
    let mut claims=report["claims"].as_array().into_iter().flatten().collect::<Vec<_>>();
    if operational{
        claims.sort_by_key(|r|usize::from(r["observations"][0]["association"]=="native-theme-version-resolution"));
    }
    for claim in claims{
        b.charge(1,c)?;
        if claim["exactSourceContradiction"]!=true||claim["state"]!="contradicted"{continue}
        let key=id(claim,b,c)?;if attempted.contains(&key){continue}
        let paths=patches_policy(&candidate,claim,operational,b,c)?;if paths.is_empty(){continue}
        let path_values=paths.iter().map(|p|json!({"path":p.path,"actual":candidate.pointer(&p.path),"present":candidate.pointer(&p.path).is_some()})).collect::<Vec<_>>();
        let diagnostic=json!({"schema":"asterion.creator-local-source-correction/1","epistemic":"conditional-source-local-observation",
            "observation":claim,"actualPriorFields":path_values,"direction":"Use the exact original evidence to revise the diagnosed fields. Keep every unrelated authored field and source identity; return a complete typed proposal. Unobserved meaning remains unresolved."});
        let mut corrective=context_for(context,&diagnostic);
        if count(&corrective,tokenizer,b,c)?>trained{
            // Existing exact source partition plan, not a truncated source
            // or a synthetic description. Only the target partition may be
            // supplied; all other originals remain for final grounding.
            let Some(source)=claim["sourceRoot"].as_str()else{continue};
            if matches!(claim["observations"][0]["association"].as_str(),Some("exact-acquired-cross-original-representation"|"exact-acquired-cross-modal-projection-representation")){continue}
            let partition=super::creator_composition::partition_documents(context,tokenizer,trained,b,c)?;
            let groups=partition["groups"].as_array().into_iter().flatten()
                .filter(|g|g["roots"].as_array().is_some_and(|r|r.iter().any(|v|v==source))).collect::<Vec<_>>();
            // A single source may have multiple original windows; don't
            // pick one arbitrarily without an exact role-owner address.
            if groups.len()!=1{continue}
            let Some(patch)=groups[0]["taskPatch"].as_object()else{continue};
            let Some(task)=corrective["task"].as_object_mut()else{continue};
            for(k,v)in patch{task.insert(k.clone(),v.clone());}
            if count(&corrective,tokenizer,b,c)?>trained{continue}
        }
        let plan=json!({"id":key,"claim":claim,"patches":paths_wire(&paths),"context":corrective,
            "priorTreeDigest":digest("creator-local-repair-prior-tree/1",raw(row),b,c)?});
        retained(&plan,b,c)?;return Ok(plan)
    }
    Ok(Value::Null)
}

fn replace(candidate:&mut Value,revised:&Value,paths:&[Patch],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut changed=false;
    for p in paths{
        b.charge(1,c)?;
        if let Some((owner,id))=&p.owner{
            if candidate.pointer(owner).is_none_or(|r|r["id"]!=id.as_str())||
                revised.pointer(owner).is_none_or(|r|r["id"]!=id.as_str()){return Ok(false)}
        }
        let (Some((parent,key)),old,new)=(p.path.rsplit_once('/'),candidate.pointer(&p.path).cloned(),revised.pointer(&p.path).cloned())else{return Ok(false)};
        if p.remove{
            if old.is_none()||new.is_some(){return Ok(false)}
            let Some(container)=candidate.pointer_mut(parent).and_then(Value::as_object_mut)else{return Ok(false)};
            let field=key.replace("~1","/").replace("~0","~");
            if container.remove(&field).is_none(){return Ok(false)}changed=true;continue
        }
        let Some(new)=new else{return Ok(false)};
        if p.missing{
            if old.is_some(){return Ok(false)}
            let Some(container)=candidate.pointer_mut(parent).and_then(Value::as_object_mut)else{return Ok(false)};
            let field=key.replace("~1","/").replace("~0","~");
            if container.insert(field,new).is_some(){return Ok(false)}changed=true;continue
        }
        let Some(old)=old else{return Ok(false)};
        if old==new{continue}
        let Some(slot)=candidate.pointer_mut(&p.path)else{return Ok(false)};
        *slot=new;changed=true;
    }
    Ok(changed)
}
fn domain(candidate:&Value,context:&Value,operational:bool,transfer:bool,elaboration:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let profile=candidate["values"][0]["value"]["derivative"].as_str().ok_or("E_TYPE: scoped Creator repair derivative")?;
    match profile{
        "K01"=>grounding::ground_character_region_sets(candidate,context,b,c),
        "K02" if transfer=>grounding::ground_methodology_transfer(candidate,context,b,c),
        "K02"=>grounding::ground_operational_methodology(candidate,context,b,c),
        "K03" if elaboration=>grounding::ground_theme_elaboration(candidate,context,b,c),
        "K03" if operational=>grounding::ground_theme_refinement(candidate,context,b,c),
        "K03"=>grounding::ground_theme_layout(candidate,context,b,c),
        "K04"=>grounding::ground_methodology(candidate,context,b,c),
        "K05"=>grounding::ground_artist(candidate,context,b,c),
        "K06" if operational=>grounding::ground_motion_readback(candidate,context,b,c),
        "K06"=>grounding::ground_composed_motion(candidate,context,b,c),
        _=>Err("E_SCOPE: local source repair applies to independent Knowledge only".into())
    }
}
/// Re-ground one actual intervention against the complete original evidence.
/// A successful subset is a scoped repair, never a new independent full
/// decode or a claim that the entire proposed Knowledge has been accepted.
fn assess_intervention(base:&Value,row:&Value,slots:&[Patch],original:&Value,revised:&Value,
    plan:&Value,context:&Value,operational:bool,transfer:bool,elaboration:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    b.with_live_scope(|b|->Result<Option<Value>>{
        let bytes=crate::native_program::value_bytes(base,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&row["value"],b.max_bytes,0)?)
            .ok_or("E_LIMIT: actual learned repair alternative")?;
        b.reserve(bytes.checked_mul(5).ok_or("E_LIMIT: local Creator repair candidate")?)?;
        let Ok(actual)=creator_tree::materialize_proposal(&row["value"])else{return Ok(None)};
        if actual["derivative"]!=base["derivative"]{return Ok(None)}
        let mut candidate=base.clone();
        if !replace(&mut candidate,&actual,slots,b,c)?{return Ok(None)}
        let tree=creator_tree::type_proposal(&candidate)?;
        let mut selected=row.clone();selected["value"]=tree.clone();
        selected["likelihoodAppliesToRawLearnedTreeOnly"]=json!(true);
        let frontier=json!({"complete":true,"values":[selected],"bounded_search":revised["bounded_search"],"decode_policy":revised["decode_policy"]});
        let grounded=domain(&frontier,context,operational,transfer,elaboration,b,c)?;
        let a=&original["bounded_search"]["sourceGrounding"];let z=&grounded["bounded_search"]["sourceGrounding"];
        let Some(repaired)=grounding::source_repair_count(a,z,b,c)?else{return Ok(None)};
        // The selected diagnosis itself must now be supported. A smaller
        // change cannot pass by repairing only an unrelated side effect.
        let target=plan["id"].as_str().ok_or("E_TYPE: local source repair address")?;
        let mut found=false;
        for measured in z["claims"].as_array().into_iter().flatten(){
            if measured["state"]=="supported"&&id(measured,b,c)?==target{found=true;break}
        }
        if !found{return Ok(None)}
        let mut result=grounded;
        let record=json!({"id":target,"patches":paths_wire(slots),"permittedPatches":plan["patches"],"repairedClaims":repaired,
            "priorTreeDigest":plan["priorTreeDigest"],"localTreeDigest":digest("creator-local-repair-result/1",&tree,b,c)?,
            "learnedTreeDigest":digest("creator-local-repair-learned/1",&row["value"],b,c)?,
            "correctiveContextDigest":digest("creator-local-repair-context/1",&plan["context"],b,c)?,
            "unrelatedOriginalStructurePreserved":true,"fullLearnedTreeEquivalent":actual==candidate,
            "independentlyAccepted":false});
        result["values"][0]["sourceLocalRepair"]=record;
        result["values"][0]["sourceRepairTeaching"]=json!({"tree":row["value"],"context":plan["context"],"fullEquivalent":actual==candidate});
        Ok(Some(result))
    })
}
/// Test complements and subgroups of a failed joint intervention. This
/// diagnostic design neither synthesizes slot values nor searches a domain
/// specific list of answers. It streams each distinct subset, in progressively
/// finer partitions, under the same native budget and cancellation as the
/// complete intervention. It does not claim exhaustive combinatorial search.
fn narrower_interventions(n:usize,mut visit:impl FnMut(&[usize])->Result<()>)->Result<()> {
    if n<2{return Ok(())}
    let mut division=n;
    let mut prior_width=0;
    loop{
        let width=n.div_ceil(division);
        if width!=prior_width{
            let mut start=0;
            while start<n{
                let end=start.saturating_add(width).min(n);
                let length=end-start;
                // Singletons already occur in the first partition. A tail
                // remainder may repeat, but does not introduce a new scope.
                if length<n&&(width==1||length>1){
                    let subset:Vec<_>=(start..end).collect();
                    visit(&subset)?;
                    let remainder=n-length;
                    if remainder>1&&remainder!=width{
                        let complement:Vec<_>=(0..start).chain(end..n).collect();
                        visit(&complement)?;
                    }
                }
                start=end;
            }
            prior_width=width;
        }
        if division==2{break}
        division=(division/2).max(2);
    }
    Ok(())
}
fn remember_success(successes:&mut BTreeMap<String,Value>,result:Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let key=result["values"][0]["sourceLocalRepair"]["localTreeDigest"].as_str().ok_or("E_TYPE: local source repair tree digest")?.to_owned();
    if successes.get(&key).is_none_or(|old|old["values"][0]["sourceRepairTeaching"]["fullEquivalent"]!=true&&result["values"][0]["sourceRepairTeaching"]["fullEquivalent"]==true){
        retained(&result,b,c)?;successes.insert(key,result);
    }
    Ok(())
}
/// Test complete actual learned alternatives independently. If every
/// complete intervention fails, isolate its implicated fields, then repeat
/// the exact full-context operation and regression checks. Distinct equally
/// admissible proposals remain unresolved; no arbitrary score is promoted.
pub(super) fn apply(original:&Value,revised:&Value,plan:&Value,context:&Value,operational:bool,transfer:bool,elaboration:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(prior)=one(original)else{return Ok(None)};
    if revised["complete"]!=true||plan["priorTreeDigest"]!=digest("creator-local-repair-prior-tree/1",raw(prior),b,c)?{return Ok(None)}
    b.reserve(crate::native_program::value_bytes(raw(prior),b.max_bytes,0)?.checked_mul(3).ok_or("E_LIMIT: actual Creator repair base")?)?;
    let base=creator_tree::materialize_proposal(raw(prior))?;
    let claim=&plan["claim"];let slots=patches_policy(&base,claim,operational,b,c)?;
    if plan["patches"]!=paths_wire(&slots)||slots.is_empty(){return Ok(None)}
    let mut successes=BTreeMap::<String,Value>::new();
    let alternatives=revised["values"].as_array().ok_or("E_TYPE: learned repair alternatives")?;
    for row in alternatives{
        b.charge(1,c)?;
        if let Some(result)=assess_intervention(&base,row,&slots,original,revised,plan,context,operational,transfer,elaboration,b,c)?{
            remember_success(&mut successes,result,b,c)?;
        }
    }
    if successes.is_empty()&&slots.len()>1{
        // A failed joint intervention warrants testing its narrower
        // controls. Index scratch is bounded by the actual slot population;
        // selected live candidates still debit the same production budget.
        let scratch=(slots.len()as u64).checked_mul(16).ok_or("E_LIMIT: repair experiment scope")?;
        b.reserve(scratch)?;
        narrower_interventions(slots.len(),|indices|{
            b.charge(indices.len()as u64+1,c)?;
            let slot_bytes=indices.iter().try_fold(0u64,|sum,&i|{
                let p=&slots[i];
                let owner=p.owner.as_ref().map_or(0,|(a,z)|a.len()+z.len());
                sum.checked_add((p.path.len()+owner)as u64+192).ok_or("E_LIMIT: repair slot storage")
            })?;
            for row in alternatives{
                let assessed=b.with_live_scope(|b|{
                    b.reserve(slot_bytes)?;
                    b.charge(1,c)?;
                    let subset=indices.iter().map(|&i|slots[i].clone()).collect::<Vec<_>>();
                    assess_intervention(&base,row,&subset,original,revised,plan,context,operational,transfer,elaboration,b,c)
                })?;
                if let Some(result)=assessed{remember_success(&mut successes,result,b,c)?;}
            }
            Ok(())
        })?;
    }
    if successes.len()==1{return Ok(successes.into_values().next())}
    if successes.len()>1&&base["derivative"]=="K03"&&claim["predicate"]=="realizes-selected-K02-interpretation"{
        let mut variants=successes.into_values();
        let Some(mut joint)=variants.next()else{return Ok(None)};
        for candidate in variants{
            joint["values"].as_array_mut().expect("measured correction values").push(candidate["values"][0].clone());
        }
        // The same exact source-diverse frontier selector compares measured
        // local repairs, not arbitrary generated graph names. Each row's
        // scoped/full learned attribution survives selection unchanged.
        let selected=super::creator_usability::select_theme_frontier(&joint,context,b,c)?;
        if selected["values"].as_array().is_some_and(|r|r.len()==1)&&selected["bounded_search"]["completeLearnedAlternativeSelection"]==true{
            return Ok(Some(selected))
        }
    }
    Ok(None)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn joint_failure_diagnosis_probes_independent_subsets_and_complements()->Result<()>{
        for n in 2..40{
            let mut saw=BTreeSet::<Vec<usize>>::new();
            narrower_interventions(n,|indices|{
                assert!(!indices.is_empty()&&indices.len()<n);
                assert!(indices.windows(2).all(|pair|pair[0]<pair[1]));
                assert!(indices.iter().all(|i|*i<n));
                saw.insert(indices.to_vec());Ok(())
            })?;
            for i in 0..n{
                assert!(saw.contains(&vec![i]));
                let complement:Vec<_>=(0..n).filter(|j|*j!=i).collect();
                assert!(saw.contains(&complement));
            }
        }
        Ok(())
    }
    #[test]fn subset_can_preserve_a_protected_dependent_field_without_inventing_values()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let base=json!({"data":{"relation":{"minimum":0,"maximum":2,"basis":"same"}}});
        let learned=json!({"data":{"relation":{"minimum":3,"maximum":4,"basis":"different"}}});
        let slots=vec![
            Patch{path:"/data/relation/minimum".into(),owner:None,missing:false,remove:false},
            Patch{path:"/data/relation/maximum".into(),owner:None,missing:false,remove:false},
        ];
        // Independent end condition: the actual upper support is four, and
        // earlier established zero remains necessary for another consumer.
        let qualifies=|v:&Value|v["data"]["relation"]["maximum"]==4&&v["data"]["relation"]["minimum"]==0&&v["data"]["relation"]["basis"]=="same";
        let mut joint=base.clone();assert!(replace(&mut joint,&learned,&slots,&mut b,&cancel)?);
        assert!(!qualifies(&joint));
        let mut verified=BTreeSet::new();
        narrower_interventions(slots.len(),|indices|{
            let subset=indices.iter().map(|&i|slots[i].clone()).collect::<Vec<_>>();
            let mut candidate=base.clone();
            if replace(&mut candidate,&learned,&subset,&mut b,&cancel)?&&qualifies(&candidate){
                verified.insert(candidate.to_string());
            }
            Ok(())
        })?;
        assert_eq!(verified.len(),1);
        assert_eq!(serde_json::from_str::<Value>(verified.iter().next().unwrap())?,json!({"data":{"relation":{"minimum":0,"maximum":4,"basis":"same"}}}));
        Ok(())
    }
    #[test]fn native_theme_refinement_repair_preserves_valid_sibling_and_shared_law()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(64<<20,30_000_000);
        let base=json!({"derivative":"K03","data":{"theme":{"shared":{"rules":{
            "balance":{"obligation":"mandatory","value":2,"variation":{"mode":"range","minimum":1,"maximum":4,
                "parameters":{"light":{"mode":"range","minimum":0,"maximum":10},"shadow":{"mode":"range","minimum":0,"maximum":5}}},
                "parameters":{"light":4,"shadow":2}}}},
            "versions":{"v":{"delta":{"refinements":{"balance":{"value":9,"parameters":{"light":7,"shadow":8}}},"overrides":{},"additions":{}}}},
            "systems":{},"relations":{}}},"content":{"theme.identity":[{"nativeRef":"id"}],"theme.representations":[{"nativeRef":"art"}],
            "theme.systems":[{"nativeRef":"sys"}],"theme.relations":[],"theme.versions":[{"nativeRef":"vers"}]},
            "objects":[],"assertions":[],"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]});
        let context=json!({"task":{"objective":{"goals":{}}}});
        let decode=|candidate:&Value|->Result<Value>{Ok(json!({"complete":true,"values":[{"value":creator_tree::type_proposal(candidate)?}]}))};
        let original=grounding::ground_theme_refinement(&decode(&base)?,&context,&mut b,&cancel)?;
        let report=&original["bounded_search"]["sourceGrounding"];
        let target_path="/data/theme/versions/v/delta/refinements/balance/value";
        let target=report["claims"].as_array().unwrap().iter().find(|r|r["path"]==target_path).unwrap();
        assert_eq!(target["state"],"contradicted");
        let spots=patches_policy(&base,target,true,&mut b,&cancel)?;
        assert_eq!(spots.len(),1);
        let plan=json!({"id":id(target,&mut b,&cancel)?,"claim":target,"patches":paths_wire(&spots),"context":context,
            "priorTreeDigest":digest("creator-local-repair-prior-tree/1",raw(one(&original).unwrap()),&mut b,&cancel)?});
        let mut learned=base.clone();
        let delta=&mut learned["data"]["theme"]["versions"]["v"]["delta"]["refinements"]["balance"];
        delta["value"]=json!(3);delta["parameters"]["light"]=json!(1);delta["parameters"]["shadow"]=json!(4);
        learned["data"]["theme"]["shared"]["rules"]["balance"]["value"]=json!(4);
        let repaired=apply(&original,&decode(&learned)?,&plan,&context,true,false,false,&mut b,&cancel)?.expect("native exact field repair");
        let material=creator_tree::materialize_proposal(raw(one(&repaired).unwrap()))?;
        assert_eq!(material.pointer(target_path),Some(&json!(3)));
        assert_eq!(material["data"]["theme"]["shared"],base["data"]["theme"]["shared"]);
        assert_eq!(material["data"]["theme"]["versions"]["v"]["delta"]["refinements"]["balance"]["parameters"],json!({"light":7,"shadow":8}));
        assert_eq!(repaired["values"][0]["sourceRepairTeaching"]["fullEquivalent"],false);
        Ok(())
    }
    #[test]fn measured_artist_repair_changes_only_the_failed_native_pulse_field()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(32<<20,1_000_000);
        let candidate=json!({"derivative":"K05","data":{"artist":{"description":"unchanged established expression",
            "pulse":{"sourceRoot":"original","basis":"measured-original-energy-pulse","lagBlocks":5,"intervalSeconds":0.8,"withheldNormalizedRecurrence":0.4}}}});
        let claim=json!({"path":"/data/artist/pulse","sourceRoot":"original","observations":[{
            "association":"exact-acquired-artist-pulse-representation","requestedLag":5,"actual":{"intervalSeconds":0.5,"withheldNormalizedRecurrence":0.4}}]});
        let patches=patches_policy(&candidate,&claim,true,&mut b,&stop)?;
        assert_eq!(patches.len(),1);
        let mut learned=candidate.clone();learned["data"]["artist"]["description"]=json!("unrelated changed description");
        learned["data"]["artist"]["pulse"]["intervalSeconds"]=json!(0.5);learned["data"]["artist"]["pulse"]["lagBlocks"]=json!(8);
        let mut actual=candidate.clone();assert!(replace(&mut actual,&learned,&patches,&mut b,&stop)?);
        assert_eq!(actual["data"]["artist"]["pulse"]["intervalSeconds"],0.5);
        assert_eq!(actual["data"]["artist"]["pulse"]["lagBlocks"],5);
        assert_eq!(actual["data"]["artist"]["description"],candidate["data"]["artist"]["description"]);
        Ok(())
    }
    #[test]fn only_diagnosed_learned_relation_field_can_change()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(64<<20,1_000_000);
        let original=json!({"data":{"theme":{"kept":{"meaning":"owner-selected"},"relation":{"sourceRoot":"source","subject":"first","object":"second","predicate":"right-of"}}},"derivative":"K03"});
        let learned=json!({"data":{"theme":{"kept":{"meaning":"unrelated rewrite"},"relation":{"sourceRoot":"another","subject":"wrong","object":"wrong","predicate":"left-of"}}},"derivative":"K03"});
        let diagnosed=json!({"path":"/data/theme/relation","observations":[{"association":"exact-region-reference"}]});
        let paths=patches(&original,&diagnosed,&mut b,&stop)?;
        let mut repaired=original.clone();
        assert!(replace(&mut repaired,&learned,&paths,&mut b,&stop)?);
        assert_eq!(repaired["data"]["theme"]["relation"]["predicate"],"left-of");
        assert_eq!(repaired["data"]["theme"]["relation"]["subject"],"first");
        assert_eq!(repaired["data"]["theme"]["relation"]["sourceRoot"],"source");
        assert_eq!(repaired["data"]["theme"]["kept"],original["data"]["theme"]["kept"]);
        let mut absent=original.clone();assert!(!replace(&mut absent,&json!({}),&paths,&mut b,&stop)?);
        Ok(())
    }
}
