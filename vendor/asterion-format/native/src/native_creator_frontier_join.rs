//! Join complete acquired alternatives across exact source groups. Instead
//! of treating one ambiguous local interpretation as global failure, search
//! for actual mutually consistent proposal combinations. Never choose a
//! distinct unresolved global alternative or fabricate a field.
use super::*;
struct Alternative{ordinal:usize,material:Value,digest:String}
struct Frame{next:usize,partial:Value,chosen:Vec<usize>,bytes:u64}
fn valid_derivative(v:&Value)->bool{
    let d=match v["derivative"].as_str(){Some("K01")=>"character",Some("K02")=>"methodology",Some("K03")=>"theme",Some("K04")=>"style",Some("K05")=>"artist",Some("K06")=>"motion",_=>return false};
    v["data"][d].is_object()
}
fn search(fragments:&[Value],expected:&Value,context:Option<&Value>,same_document:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    // Same-original windows must cover an exact original once, in primary order.
    // They are not independent source groups, even if they contain distinct content.
    let document=if same_document{
        let source=super::document_windows::source(context.ok_or("E_INTEGRITY: Creator document context")?,b,c)?.ok_or("E_INTEGRITY: Creator document original")?;
        let spans=super::document_windows::primary(&source,b,c)?.ok_or("E_INTEGRITY: Creator document coverage")?;
        if expected!=&json!([source.root])||fragments.len()!=spans.len(){return Err("E_INTEGRITY: complete same-original partition roster".into())}
        Some((source,spans))
    }else{None};
    let expected=rows(expected)?;
    let mut wanted=BTreeSet::new();for v in expected{b.charge(1,c)?;if !wanted.insert(root(v)?){return Err("E_EVIDENCE: repeated Creator frontier roots".into())}}
    let mut covered=BTreeSet::new();let mut frontiers=Vec::new();
    for (window,fragment) in fragments.iter().enumerate(){
        let roots=rows(&fragment["roots"])?;
        if roots.is_empty(){return Err("E_EVIDENCE: Creator frontier source group".into())}
        if let Some((source,spans))=&document{
            let(i,a,z)=spans[window];
            if fragment["roots"]!=json!([source.root])||fragment["partitionReceipt"]!=super::document_windows::receipt(source,i,a,z){return Err("E_INTEGRITY: Creator document span receipt".into())}
            covered.insert(source.root);
        }else{
            for source in roots{let key=root(source)?;b.charge(1,c)?;if !wanted.contains(key)||!covered.insert(key){return Err("E_EVIDENCE: overlapping Creator frontier source groups".into())}}
        }
        let decoded=&fragment["decoded"];
        let Some(values)=decoded["values"].as_array().filter(|v|decoded["complete"]==true&&!v.is_empty())else{
            return Ok(miss("incomplete-local-acquired-frontier",json!({"roots":roots})))
        };
        let mut alternatives=Vec::new();
        let mut digests=BTreeSet::new();
        for(i,row)in values.iter().enumerate(){
            b.charge(1,c)?;
            let tree=&row["value"];
            let extent=crate::native_program::value_bytes(tree,b.max_bytes,0)?;
            b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: Creator frontier materialization")?)?;
            let Ok(mut material)=creator_tree::materialize_proposal(tree)else{return Ok(miss("invalid-local-acquired-alternative",json!({"roots":roots,"ordinal":i})))};
            if !valid_derivative(&material){return Ok(miss("invalid-local-acquired-derivative",json!({"roots":roots,"ordinal":i})))}
            if let Some((source,spans))=&document{
                let(primary,a,z)=spans[window];
                // Rebase before comparing fields: equal local offsets may refer
                // to different original rules and different literals to one rule.
                if super::document_windows::bridge_rebase(&mut material,source,primary,a,z,spans,b,c)?.is_none(){
                    return Ok(miss("unresolved-document-window-policy-anchor",json!({"sourceWindow":fragment["partitionReceipt"],"ordinal":i,"actualLocalProposal":material})))
                }
            }
            let digest=crate::operative::digest_metered("creator-frontier-local-alternative/1",&material,&mut|n|b.charge(n,c))?;
            if digests.insert(digest.clone()){alternatives.push(Alternative{ordinal:i,material,digest});}
            else if alternatives.iter().find(|a|a.digest==digest).is_none_or(|a|a.material!=material){return Err("E_INTEGRITY: local Creator material digest collision".into())}
        }
        frontiers.push(alternatives);
    }
    if covered!=wanted||frontiers.len()<2{return Err("E_EVIDENCE: incomplete Creator frontier roots".into())}
    let mut stack=vec![Frame{next:0,partial:Value::Null,chosen:vec![],bytes:0}];
    let mut unique=None::<(String,Value,Vec<usize>)>;let mut distinct=BTreeMap::<String,(Value,Vec<usize>)>::new();let mut compatible=0u64;let mut rejected=0u64;
    let mut probes=0u64;
    while !stack.is_empty(){
        b.charge(1,c)?;
        let depth=stack.len()-1;
        let frame=stack.last_mut().unwrap();
        if frame.next>=frontiers[depth].len(){
            let done=stack.pop().unwrap();b.release(done.bytes);continue
        }
        let i=frame.next;frame.next+=1;
        let alternative=&frontiers[depth][i];
        let mut chosen=frame.chosen.clone();chosen.push(i);
        probes=probes.checked_add(1).ok_or("E_LIMIT: source alternative join probes")?;
        let next=b.with_live_scope(|b|->Result<Option<Value>>{
            let extent=crate::native_program::value_bytes(&frame.partial,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&alternative.material,b.max_bytes,0)?).ok_or("E_LIMIT: Creator merged frontier extent")?;
            b.reserve(extent.checked_mul(3).ok_or("E_LIMIT: Creator frontier merge working state")?)?;
            if depth==0{return Ok(Some(alternative.material.clone()))}
            if frame.partial["derivative"]!=alternative.material["derivative"]{return Ok(None)}
            let mut partial=frame.partial.clone();
            let mut merger=Merge{origins:BTreeMap::from([(String::new(),0)]),current:depth,b,c};
            if merger.merge(&mut partial,alternative.material.clone(),"",0,false)?.is_some(){return Ok(None)}
            Ok(Some(partial))
        })?;
        let Some(material)=next else{rejected=rejected.saturating_add(1);continue};
        if depth+1<frontiers.len(){
            let bytes=crate::native_program::value_bytes(&material,b.max_bytes,0)?.checked_add(chosen.len()as u64*16+256).ok_or("E_LIMIT: retained Creator partial frontier")?;
            b.reserve(bytes)?;stack.push(Frame{next:0,partial:material,chosen,bytes});continue
        }
        let policy=&material["data"]["methodology"]["writtenPolicy"];
        if material["derivative"]=="K02"&&policy["source"].is_string(){
            let mut metering_fault=false;
            if let Err(error)=written_rules::evaluate(policy,&Value::Null,&Value::Null,|cost|{let result=b.charge(cost,c);metering_fault|=result.is_err();result}){
                if metering_fault||error.to_string().starts_with("E_RESOURCE"){return Err(error)}
                rejected=rejected.saturating_add(1);continue
            }
        }
        compatible=compatible.checked_add(1).ok_or("E_LIMIT: actual compatible Creator alternatives")?;
        let digest=crate::operative::digest_metered("creator-frontier-joined-material/1",&material,&mut|n|b.charge(n,c))?;
        if context.is_some(){
            if let Some((old,_))=distinct.get(&digest){
                if old!=&material{return Err("E_INTEGRITY: joined Creator material digest collision".into())}
            }else{
                let bytes=crate::native_program::value_bytes(&material,b.max_bytes,0)?.checked_add(chosen.len()as u64*16+512).ok_or("E_LIMIT: retained Creator compatible alternative")?;
                b.reserve(bytes)?;distinct.insert(digest,(material,chosen));
            }
            continue
        }
        if let Some((old,prior,prior_choices))=&unique{
            if old!=&digest{
                // Two different coherent global trees are genuine ambiguity.
                // Provide an unresolved diagnostic, not one convenient answer.
                let describe=|choices:&[usize]|choices.iter().enumerate().map(|(j,i)|json!({"roots":fragments[j]["roots"],
                    "alternativeOrdinal":frontiers[j][*i].ordinal,"proposalDigest":frontiers[j][*i].digest})).collect::<Vec<_>>();
                return Ok(miss("distinct-compatible-global-alternatives",json!({"compatibleExamples":[
                    {"materialDigest":old,"sourceChoices":describe(prior_choices)},{"materialDigest":digest,"sourceChoices":describe(&chosen)}],
                    "compatibleCountAtLeast":compatible,"completeFrontierSearch":false,"partialProbes":probes,"rejectedPartialBranches":rejected,
                    "sameEntityEstablished":false,"noAlternativeSelected":true})));
            }
            if prior!=&material{return Err("E_INTEGRITY: joined Creator material digest collision".into())}
        }else{
            let bytes=crate::native_program::value_bytes(&material,b.max_bytes,0)?.checked_add(chosen.len()as u64*16+512).ok_or("E_LIMIT: retained Creator compatible result")?;
            b.reserve(bytes)?;unique=Some((digest,material,chosen));
        }
    }
    let mut dominance=Value::Null;
    let distinct_count=if context.is_some(){distinct.len()}else{usize::from(unique.is_some())};
    if let Some(context)=context{
        if distinct.len()==1{
            let (digest,(material,choices))=distinct.pop_first().unwrap();
            unique=Some((digest,material,choices));
        }else if distinct.len()>1{
            let alternatives=distinct.iter().map(|(digest,(material,_))|Ok(json!({"value":creator_tree::type_proposal(material)?,"joinedMaterialDigest":digest}))).collect::<Result<Vec<_>>>()?;
            let decoded=json!({"complete":true,"values":alternatives,"decode_policy":"complete-compatible-joint-source-frontier"});
            let size=crate::native_program::value_bytes(&decoded,b.max_bytes,0)?;
            b.reserve(size.checked_mul(2).ok_or("E_LIMIT: actual complete Creator frontier grounding")?)?;
            let profile=distinct.values().next().unwrap().0["derivative"].as_str().unwrap_or("");
            use crate::native_program::creator_grounding as g;
            let observed=match profile{
                "K01"=>g::ground_character_region_sets(&decoded,context,b,c)?,
                "K02" if same_document=>g::ground_operational_methodology(&decoded,context,b,c)?,
                "K03" if same_document=>g::ground_theme_layout(&decoded,context,b,c)?,
                "K06" if same_document=>g::ground_composed_motion(&decoded,context,b,c)?,
                "K02"=>g::ground_proportional_methodology(&decoded,context,b,c)?,
                "K03"=>g::ground_physical(&decoded,context,b,c)?,
                "K05"=>g::ground_artist(&decoded,context,b,c)?,
                _=>g::ground_methodology(&decoded,context,b,c)?
            };
            let rows=rows(&observed["values"])?;
            if rows.len()!=distinct.len(){return Ok(miss("incomplete-actual-frontier-grounding",json!({"completeFrontierSearch":true,"noAlternativeSelected":true})))}
            let keys=distinct.keys().cloned().collect::<Vec<_>>();
            for(i,row)in rows.iter().enumerate(){
                if row["joinedMaterialDigest"]!=keys[i]||!row["sourceGrounding"]["claims"].is_array(){
                    return Ok(miss("incomplete-actual-frontier-grounding",json!({"completeFrontierSearch":true,"noAlternativeSelected":true})))
                }
            }
            let measured_bytes=crate::native_program::value_bytes(&observed,b.max_bytes,0)?;
            b.reserve(measured_bytes.checked_mul(2).ok_or("E_LIMIT: retained actual Creator grounding alternatives")?)?;
            let groundings=rows.iter().map(|r|r["sourceGrounding"].clone()).collect::<Vec<_>>();
            if let Some((index,proof))=grounded_winner(&groundings,b,c)?{
                let key=&keys[index];
                let (material,choices)=distinct.remove(key).unwrap();
                dominance=json!({"schema":"asterion.creator-grounded-frontier-choice/1","selectedMaterialDigest":key,
                    "comparedMaterialDigests":keys,"strictRepairProofs":proof,"actualGroundingReports":groundings,
                    "allCoherentMaterialsCompared":true,"independentAcceptance":false,"semanticTruthEstablished":false});
                unique=Some((key.clone(),material,choices));
            }else{
                let material_bytes=distinct.values().try_fold(0u64,|n,(material,_)|->Result<u64>{
                    n.checked_add(crate::native_program::value_bytes(material,b.max_bytes,0)?).ok_or_else(||"E_LIMIT: retained competing Creator materials".into())
                })?;
                b.reserve(material_bytes.checked_add(measured_bytes).and_then(|n|n.checked_mul(3)).ok_or("E_LIMIT: retained exact competing proposals")?)?;
                let mut examples=distinct.iter().enumerate().map(|(i,(digest,(material,choices)))|json!({"materialDigest":digest,
                    "material":material,"actualGrounding":groundings[i],"sourceChoices":choices.iter().enumerate().map(|(j,k)|json!({"roots":fragments[j]["roots"],
                    "alternativeOrdinal":frontiers[j][*k].ordinal,"proposalDigest":frontiers[j][*k].digest})).collect::<Vec<_>>()})).collect::<Vec<_>>();
                if same_document{for example in &mut examples{if let Some(choices)=example["sourceChoices"].as_array_mut(){for(j,row)in choices.iter_mut().enumerate(){row["sourceWindow"]=fragments[j]["partitionReceipt"].clone();}}}}
                return Ok(miss("no-source-proven-dominant-global-alternative",json!({"completeFrontierSearch":true,"distinctCoherentMaterials":distinct_count,
                    "actualCompetingProposals":examples,"partialProbes":probes,"rejectedPartialBranches":rejected,
                    "noAlternativeSelected":true,"canonicalTruth":false})));
            }
        }
    }
    let Some((digest,_,choices))=unique else{return Ok(miss("no-compatible-global-proposal",json!({"completeFrontierSearch":true,"partialProbes":probes,"rejectedPartialBranches":rejected})))};
    let selected=choices.iter().enumerate().map(|(j,i)|{
        let mut fragment=fragments[j].clone();
        let ordinal=frontiers[j][*i].ordinal;
        let alternative=fragment["decoded"]["values"][ordinal].clone();
        fragment["decoded"]["values"]=json!([alternative]);
        fragment
    }).collect::<Vec<_>>();
    let selected=json!(selected);
    let size=crate::native_program::value_bytes(&selected,b.max_bytes,0)?;
    b.reserve(size.checked_mul(2).ok_or("E_LIMIT: retained selected Creator alternatives")?)?;
    let mut result=if same_document{super::document_windows::compose_document_bridges(&selected,&json!(expected),context.unwrap(),b,c)?}else{compose_relational(&selected,&json!(expected),b,c)?};
    if result["complete"]==true{
        let actual=creator_tree::materialize_proposal(&result["values"][0]["value"])?;
        let actual_digest=crate::operative::digest_metered("creator-frontier-joined-material/1",&actual,&mut|n|b.charge(n,c))?;
        if actual_digest!=digest{return Err("E_INTEGRITY: selected Creator frontier recomposition changed".into())}
    }
    let mut witness=json!({"schema":"asterion.creator-compatible-joint-frontier/1","uniqueJoinedMaterialDigest":digest,
        "completeFrontierSearch":true,"compatibleCombinations":compatible,"partialProbes":probes,"rejectedPartialBranches":rejected,
        "chosenSourceAlternatives":choices.iter().enumerate().map(|(j,i)|json!({"roots":fragments[j]["roots"],
            "ordinal":frontiers[j][*i].ordinal,"proposalDigest":frontiers[j][*i].digest})).collect::<Vec<_>>(),
        "independentAcceptance":false,"semanticTruthEstablished":false});
    if same_document{
        witness["sameOriginal"]=json!(true);
        witness["independentOriginals"]=json!(false);
        if let Some(chosen)=witness["chosenSourceAlternatives"].as_array_mut(){
            for(j,row)in chosen.iter_mut().enumerate(){row["sourceWindow"]=fragments[j]["partitionReceipt"].clone();}
        }
    }
    if dominance.is_object(){
        witness.as_object_mut().unwrap().remove("uniqueJoinedMaterialDigest");
        witness["selectedJoinedMaterialDigest"]=json!(digest);
        witness["distinctCoherentMaterials"]=json!(distinct_count);
        witness["sourceGroundedDominance"]=dominance;
    }
    let bytes=crate::native_program::value_bytes(&witness,b.max_bytes,0)?;
    b.reserve(bytes.checked_mul(3).ok_or("E_LIMIT: joined Creator frontier receipt")?)?;
    result["bounded_search"]["composition"]["jointFrontier"]=witness.clone();
    if let Some(values)=result["values"].as_array_mut(){for row in values{row["composition"]["jointFrontier"]=witness.clone();}}
    Ok(result)
}
fn grounded_winner(reports:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,Vec<Value>)>>{
    use crate::native_program::creator_grounding::source_repair_count;
    // A candidate must directly repair an exact contradiction of every
    // other coherent material without losing any prior supported claim.
    // A numerical ranking, majority vote or unverified omission is never
    // used to arbitrate multiple semantically viable constructions.
    for (i,next)in reports.iter().enumerate(){
        b.charge(1,c)?;
        let mut proof=Vec::new();
        for(j,prior)in reports.iter().enumerate(){
            if i==j{continue}
            let Some(repaired)=source_repair_count(prior,next,b,c)?else{break};
            proof.push(json!({"priorOrdinal":j,"repairedExactClaims":repaired}));
        }
        if proof.len()+1==reports.len(){return Ok(Some((i,proof)))}
    }Ok(None)
}
pub(super) fn compose(fragments:&Value,expected:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    compose_policy(fragments,expected,None,false,b,c)
}
pub(super) fn compose_grounded(fragments:&Value,expected:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    compose_policy(fragments,expected,Some(context),false,b,c)
}
pub(super) fn compose_document_grounded(fragments:&Value,expected:&Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    compose_policy(fragments,expected,Some(context),true,b,c)
}
fn compose_policy(fragments:&Value,expected:&Value,context:Option<&Value>,same_document:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let groups=rows(fragments)?;
    if groups.iter().all(|f|f["decoded"]["values"].as_array().is_some_and(|v|v.len()<=1)){return if same_document{super::document_windows::compose_document_addressed(fragments,expected,context.unwrap(),b,c)}else{compose_relational(fragments,expected,b,c)}}
    let old=b.max_work;
    b.max_work=b.work.saturating_add(old.saturating_sub(b.work)/2);
    let result=b.with_live_scope(|b|search(groups,expected,context,same_document,b,c));
    b.max_work=old;
    match result{
        Ok(v)=>{let bytes=crate::native_program::value_bytes(&v,b.max_bytes,0)?;b.reserve(bytes.checked_add(256).ok_or("E_LIMIT: retained Creator joint frontier")?)?;Ok(v)},
        Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|p|e.to_string().starts_with(p))=>
            Ok(miss("joint-frontier-resource-pending",json!({"partialSearch":true,"noAlternativeSelected":true}))),
        Err(e)=>Err(e)
    }
}
#[cfg(test)]mod tests{
    use super::*;
    fn tree(material:&str,extra:&str)->Result<Value>{
        creator_tree::type_proposal(&json!({"derivative":"K03","data":{"theme":{"shared":{"material":material},"local":{(extra):true}}},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]}))
    }
    fn fragment(root:&str,trees:Vec<Value>)->Value{
        json!({"roots":[root],"partitionReceipt":{"roots":[root],"taskPatchDigest":"a".repeat(64)},
            "decoded":{"complete":true,"values":trees.into_iter().map(|v|json!({"value":v})).collect::<Vec<_>>()}})
    }
    #[test]fn actual_original_geometry_resolves_joint_ambiguity_without_deleting_claims()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let root="original-pin";
        let candidate=|predicate:&str|creator_tree::type_proposal(&json!({"derivative":"K03","data":{"theme":{"shared":{
            "sourceRoot":root,"relationship":predicate,"roles":["r/0","r/1"]}}},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[]}));
        let independent=creator_tree::type_proposal(&json!({"derivative":"K03","data":{"theme":{"independent":{"material":"stone"}}},
            "objects":[],"assertions":[],"content":{},"discovery":{},"exports":{},"mechanisms":[],"operations":{},"relations":[],"uncertainty":[] }))?;
        let a=fragment("a",vec![candidate("right-of")?,candidate("left-of")?]);
        let z=fragment("z",vec![independent]);
        let region=|id:&str,rect:[u64;4],name:&str|json!({"complete":true,
            "scope":{"regionId":id,"encodedRasterRect":rect,"sourceWidth":100,"sourceHeight":80},
            "alternatives":[{"value":{"object":name},"searchComplete":true,"independentlyAccepted":false}]});
        let context=json!({"task":{"evidence":[{"root":root,"native":{"observations":[{"width":100,"height":80}],
            "learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1","sourceSha256":root,"modality":"image","independentlyAccepted":false,
                "windows":[region("r/0",[0,0,40,40],"figure"),region("r/1",[60,0,100,40],"table")]}}}]}});
        let actual=compose_grounded(&json!([a,z]),&json!(["a","z"]),&context,&mut b,&c)?;
        assert_eq!(actual["complete"],true);
        let material=creator_tree::materialize_proposal(&actual["values"][0]["value"])?;
        assert_eq!(material["data"]["theme"]["shared"]["relationship"],"left-of");
        assert_eq!(material["data"]["theme"]["independent"]["material"],"stone");
        let receipt=&actual["values"][0]["composition"]["jointFrontier"]["sourceGroundedDominance"];
        assert_eq!(receipt["allCoherentMaterialsCompared"],true);
        assert_eq!(receipt["strictRepairProofs"][0]["repairedExactClaims"],1);
        let no_source=compose_grounded(&json!([a,z]),&json!(["a","z"]),&json!({}),&mut b,&c)?;
        assert_eq!(no_source["complete"],false);
        assert_eq!(no_source["bounded_search"]["composition"]["detail"]["noAlternativeSelected"],true);
        Ok(())
    }
    #[test]fn unique_cross_source_consistent_alternative_is_constructed_and_ambiguity_is_retained()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let a=fragment("a",vec![tree("wood","alpha")?,tree("stone","alpha")?]);
        let z=fragment("z",vec![tree("stone","beta")?]);
        let actual=compose(&json!([a,z]),&json!(["a","z"]),&mut b,&c)?;
        assert_eq!(actual["complete"],true);
        let material=creator_tree::materialize_proposal(&actual["values"][0]["value"])?;
        assert_eq!(material["data"]["theme"]["shared"]["material"],"stone");
        assert_eq!(material["data"]["theme"]["local"],json!({"alpha":true,"beta":true}));
        let witness=&actual["values"][0]["composition"]["jointFrontier"];
        assert_eq!(witness["chosenSourceAlternatives"][0]["ordinal"],1);
        assert_eq!(witness["completeFrontierSearch"],true);
        let z=fragment("z",vec![tree("stone","beta")?,tree("wood","beta")?]);
        let ambiguous=compose(&json!([a,z]),&json!(["a","z"]),&mut b,&c)?;
        assert_eq!(ambiguous["complete"],false);assert_eq!(ambiguous["bounded_search"]["composition"]["reason"],"distinct-compatible-global-alternatives");
        assert_eq!(ambiguous["bounded_search"]["composition"]["detail"]["noAlternativeSelected"],true);Ok(())
    }
}
