//! Cross-original, typed local Character appearance evidence. Compare
//! separately interpreted apertures by exact acquired semantic region label,
//! never crop index, global coordinates, or assumed physical identity.
use super::*;

#[derive(Clone)]
struct Local{bounds:[u64;4],window:usize,id:String,fields:BTreeMap<String,Value>}
type Key=(String,String);
// Explicit keyed object alignment across complete acquired alternatives.
// Collection indices are presentation order, not a stable semantic region
// identifier. A repeated key in any reading is unresolved, never first wins.
fn keyed_local_values(value:&Value,path:&str,out:&mut BTreeMap<Key,BTreeMap<String,Value>>,duplicate:&mut BTreeSet<Key>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(path.len()as u64+1,c)?;
    match value{
        Value::Object(fields)=>{
            let labels=fields.iter().filter(|(k,v)|matches!(k.as_str(),"regionLabel"|"region")&&v.as_str().is_some_and(|s|!s.is_empty())).collect::<Vec<_>>();
            if labels.len()==1{
                let(key,label)=labels[0];let identity=(pointer(path,key),label.as_str().unwrap().to_owned());
                let appearance=fields.iter().filter(|(k,v)|!matches!(k.as_str(),"region"|"regionLabel"|"id"|"identity"|"canonicalIdentity"|"name"|"coordinates"|"bounds"|"position")&&matches!(v,Value::Number(_)|Value::String(_)|Value::Bool(_)))
                    .map(|(k,v)|(k.clone(),v.clone())).collect::<BTreeMap<_,_>>();
                if !appearance.is_empty(){
                    let size=crate::native_program::value_bytes(&json!(appearance),b.max_bytes,0)?;
                    b.reserve(size.checked_add((identity.0.len()+identity.1.len())as u64+256).ok_or("E_LIMIT: acquired keyed region fields")?)?;
                    if out.insert(identity.clone(),appearance).is_some(){duplicate.insert(identity);}
                }
            }
            for(k,v)in fields{if v.is_array()||v.is_object(){keyed_local_values(v,&pointer(path,k),out,duplicate,b,c)?;}}
        },
        Value::Array(rows)=>for v in rows{keyed_local_values(v,&format!("{path}/*"),out,duplicate,b,c)?;},
        _=>{}
    }Ok(())
}
fn keyed_agreement(window:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Key,BTreeMap<String,Value>>>{
    if window["complete"]!=true{return Ok(BTreeMap::new())}
    let Some(rows)=window["alternatives"].as_array().filter(|a|!a.is_empty())else{return Ok(BTreeMap::new())};
    let mut agreed=None::<BTreeMap<Key,BTreeMap<String,Value>>>;
    for row in rows{
        if row["searchComplete"]!=true||row["independentlyAccepted"]!=false{return Ok(BTreeMap::new())}
        let mut current=BTreeMap::new();let mut ambiguous=BTreeSet::new();
        keyed_local_values(&row["value"],"",&mut current,&mut ambiguous,b,c)?;
        current.retain(|key,_|!ambiguous.contains(key));
        if let Some(prior)=agreed.as_mut(){
            prior.retain(|key,fields|{
                let Some(other)=current.get(key)else{return false};
                fields.retain(|k,v|other.get(k)==Some(v));!fields.is_empty()
            });
        }else{agreed=Some(current)}
    }Ok(agreed.unwrap_or_default())
}
fn locals(native:&Value,report:&Value,keyed:bool,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Key,Local>>{
    let mut candidates=BTreeMap::<Key,Vec<Local>>::new();let mut ids=BTreeSet::new();let mut duplicates=BTreeSet::new();
    for(i,row)in report["windows"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;
        let scope=&row["scope"];
        let(Some(id),Some(bounds),Some(w),Some(h))=(scope["regionId"].as_str(),rect(&scope["encodedRasterRect"]),scope["sourceWidth"].as_u64(),scope["sourceHeight"].as_u64())else{continue};
        if !ids.insert(id){duplicates.insert(id);}
        if scope["parentRegionId"].as_str().is_none_or(str::is_empty)||row["operation"]!="interpret/image"||
            row["inputSha256"].as_str().is_none_or(|v|v.len()!=64)||row["outputSha256"].as_str().is_none_or(|v|v.len()!=64)
            ||bounds[0]>=bounds[2]||bounds[1]>=bounds[3]||bounds[2]>w||bounds[3]>h||
            native["observations"].as_array().is_none_or(|a|!a.iter().any(|o|o["width"]==w&&o["height"]==h)){continue}
        if keyed{
            for(key,fields)in keyed_agreement(row,b,c)?{
                let extent=crate::native_program::value_bytes(&json!(fields),b.max_bytes,0)?;
                b.reserve(extent.checked_add((key.0.len()+key.1.len()+id.len())as u64+512).ok_or("E_LIMIT: actual keyed local Character region")?)?;
                candidates.entry(key).or_default().push(Local{bounds,window:i,id:id.to_owned(),fields});
            }
            continue
        }
        let fields=agreement(row,b,c)?;
        // Require one explicit region role on a common object. Array order
        // is not a region identity, and unnamed or multi-labelled windows
        // remain available in their original report rather than merged.
        let labels=fields.iter().filter_map(|(role,value)|{
            let(object,key)=role.rsplit_once('/')?;
            if !matches!(key,"regionLabel"|"region")||object.split('/').any(|part|!part.is_empty()&&part.bytes().all(|c|c.is_ascii_digit())){return None}
            Some((role,object,value.as_str().filter(|s|!s.is_empty())?))
        }).collect::<Vec<_>>();
        if labels.len()!=1{continue}
        let(label_role,object,label)=labels[0];let prefix=format!("{object}/");
        let local=fields.iter().filter_map(|(role,value)|{
            let remainder=role.strip_prefix(&prefix)?;
            if role==label_role||remainder.contains('/')||matches!(remainder,"id"|"identity"|"canonicalIdentity"|"name"|"coordinates"|"bounds"|"position"){return None}
            Some((remainder.to_owned(),value.clone()))
        }).collect::<BTreeMap<_,_>>();
        if local.is_empty(){continue}
        let key=(label_role.clone(),label.to_owned());
        let extent=crate::native_program::value_bytes(&json!(local),b.max_bytes,0)?;
        b.reserve(extent.checked_add((key.0.len()+key.1.len()+id.len())as u64+512).ok_or("E_LIMIT: acquired local Character region")?)?;
        candidates.entry(key).or_default().push(Local{bounds,window:i,id:id.to_owned(),fields:local});
    }
    let mut result=BTreeMap::new();
    for(key,mut values)in candidates{
        values.retain(|v|!duplicates.contains(v.id.as_str()));
        b.charge(values.len()as u64+1,c)?;
        let Some(best)=values.iter().min_by_key(|v|(v.bounds[2]-v.bounds[0])as u128*(v.bounds[3]-v.bounds[1])as u128)else{continue};
        // The narrowest may only represent a nested occurrence, never an
        // arbitrary incomparable location sharing the same learned label.
        if values.iter().all(|v|v.id==best.id||contains(v.bounds,best.bounds)){result.insert(key,best.clone());}
    }
    Ok(result)
}
/// Exact acquired role apertures shared by Character and Style studies.
/// The caller must independently establish the applicable original scope.
pub(super) fn style_anchors(native:&Value,report:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=locals(native,report,true,b,c)?;
    Ok(json!(rows.into_iter().map(|((role,label),local)|json!({
        "role":role,"label":label,"bounds":local.bounds,"window":local.window,
        "fields":local.fields})).collect::<Vec<_>>()))
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    summarize_policy(context,false,b,c)
}
pub(super) fn summarize_keyed(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    summarize_policy(context,true,b,c)
}
fn summarize_policy(context:&Value,keyed:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["referenceConstruction"]!=true||!goals["selectedIdentity"].is_string()||
        context["task"]["objective"]["identity"]!=goals["selectedIdentity"]{return Ok(None)}
    let Some(roots)=goals["referenceRoots"].as_array()else{return Ok(None)};
    let Some(allowed)=roots.iter().map(Value::as_str).collect::<Option<BTreeSet<_>>>().filter(|a|a.len()==roots.len())else{return Ok(None)};
    let mut originals=BTreeMap::new();let mut repeated=BTreeSet::new();
    for(index,row)in context["task"]["evidence"].as_array().into_iter().flatten().enumerate(){
        b.charge(1,c)?;let Some(root)=row["root"].as_str().filter(|r|allowed.contains(r)&&r.len()==64&&r.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))else{continue};
        let native=&row["native"];let custody=&native["referenceCustody"];
        if row["sha256"]!=root||!row["mime"].as_str().is_some_and(|s|s.starts_with("image/"))||custody["schema"]!="asterion.creator-reference-custody/1"||
            custody["sha256"]!=root||custody["size"]!=row["bytes"]||custody["mime"]!=row["mime"]||row["bytes"].as_u64().unwrap_or(0)==0{continue}
        let Some(groups)=row["groups"].as_array().and_then(|a|a.iter().map(Value::as_str).collect::<Option<BTreeSet<_>>>()).filter(|g|g.contains(root))else{continue};
        let Some(report)=accepted_report(native,root,"image").filter(|r|r["producerRevision"]==row["provenance"]["receipt"]["revision"]&&r["producerRevision"].as_str().is_some_and(|v|!v.is_empty()))else{continue};
        if originals.insert(root,(index,groups,native,report)).is_some(){repeated.insert(root);}
    }
    originals.retain(|root,_|!repeated.contains(root));
    let Some((&held,(held_index,held_groups,held_native,held_report)))=originals.last_key_value()else{return Ok(None)};
    let mut used=held_groups.clone();let mut fit=Vec::new();
    for(&root,(index,groups,native,report))in &originals{
        b.charge(groups.len()as u64+1,c)?;if root==held||!groups.is_disjoint(&used){continue}
        used.extend(groups.iter().copied());fit.push((root,*index,*native,*report))
    }
    if fit.len()<2{return Ok(None)}
    let mut by_region=BTreeMap::<Key,BTreeMap<String,BTreeMap<String,(Value,Vec<Value>)>>>::new();
    let roots=fit.iter().map(|v|v.0).collect::<Vec<_>>();
    for(root,index,native,report)in fit{
        for(label,local)in locals(native,report,keyed,b,c)?{
            for(role,value)in local.fields{
                b.charge(1,c)?;
                let key=crate::operative::digest_metered("creator-local-character-role/1",&value,&mut|n|b.charge(n,c))?;
                let proof=json!({"sourceRoot":root,"window":local.window,"bounds":local.bounds,
                    "evidencePointer":format!("/task/evidence/{index}/native/learnedInterpretation/windows/{}/alternatives",local.window)});
                b.reserve(crate::native_program::value_bytes(&proof,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: exact local Character fit support")?)?;
                by_region.entry(label.clone()).or_default().entry(role).or_default().entry(key)
                    .or_insert_with(||(value,vec![])).1.push(proof);
            }
        }
    }
    let held_locals=locals(held_native,held_report,keyed,b,c)?;
    let mut regions=Vec::new();
    for((label_role,label),roles)in by_region{
        let held_local=held_locals.get(&(label_role.clone(),label.clone()));
        let mut observations=Vec::new();
        for(role,alternatives)in roles{
            b.charge(1,c)?;let support=alternatives.values().map(|(_,proof)|proof.len()).sum::<usize>();
            if support<2{continue}
            let held_value=held_local.and_then(|v|v.fields.get(&role));
            let state=if alternatives.len()>1{"fit-variation"}else if let Some(value)=held_value{
                if value==&alternatives.values().next().unwrap().0{"held-agreement"}else{"held-difference"}
            }else{"held-unobserved"};
            let row=json!({"role":role,"fitAlternatives":alternatives.into_values().map(|(value,proof)|json!({"value":value,"sourceSupport":proof})).collect::<Vec<_>>(),
                "heldValue":held_value,"state":state,"identityInvariantEstablished":false});
            b.reserve(crate::native_program::value_bytes(&row,b.max_bytes,0)?.checked_add(256).ok_or("E_LIMIT: retained local Character alternatives")?)?;
            observations.push(row);
        }
        if observations.is_empty(){continue}
        regions.push(json!({"regionLabelRole":label_role,"regionLabel":label,"observations":observations,
            "heldSourceAperture":held_local.map(|local|json!({"root":held,"bounds":local.bounds,"window":local.window,
                "evidencePointer":format!("/task/evidence/{held_index}/native/learnedInterpretation/windows/{}/alternatives",local.window)}))}));
    }
    if regions.is_empty(){return Ok(None)}
    let mut report=json!({"schema":if keyed{"asterion.creator-character-local-appearance/2"}else{"asterion.creator-character-local-appearance/1"},"fitOriginals":roots,"withheldOriginal":held,
        "regions":regions,"fitPredictionsExcludeHoldout":true,"scope":"exact acquired local label role, not physical region identity",
        "sameIdentityEstablished":false,"canonicalTruth":false,"independentLearnedConstructionVerified":false});
    if keyed{report["keyedObjectsIndependentOfArrayOrder"]=json!(true);}
    Ok(Some(report))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn local_appearance_preserves_variation_and_withholds_incomparable_apertures()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let window=|id:&str,bounds:[u64;4],color:&str|json!({"complete":true,"operation":"interpret/image",
            "inputSha256":"a".repeat(64),"outputSha256":"b".repeat(64),"scope":{"regionId":id,"parentRegionId":"whole",
            "sourceWidth":100,"sourceHeight":100,"encodedRasterRect":bounds},
            "alternatives":[{"value":{"regionLabel":"pendant","color":color,"material":"metal"},"searchComplete":true,"independentlyAccepted":false}]});
        let row=|id:&str,color:&str,offset:u64|{
            let root=id.repeat(64);json!({"root":root,"sha256":root,"bytes":42,"mime":"image/png","groups":[root],"provenance":{"receipt":{"revision":"producer"}},
                "native":{"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"mime":"image/png","size":42},
                "observations":[{"width":100,"height":100}],"learnedInterpretation":{"schema":"nexus.creator-acquired-observation/1",
                "modality":"image","sourceSha256":root,"producerRevision":"producer","independentlyAccepted":false,
                "windows":[window("detail",[offset,10,offset+20,30],color)]}}})
        };
        let rows=vec![row("1","silver",0),row("2","gold",20),row("3","blue",40)];
        let mut q=json!({"task":{"objective":{"identity":"owner","goals":{"referenceConstruction":true,"selectedIdentity":"owner",
            "referenceRoots":rows.iter().map(|r|r["root"].clone()).collect::<Vec<_>>()}},"evidence":rows}});
        let actual=summarize(&q,&mut b,&c)?.unwrap();let r=&actual["regions"][0];
        assert_eq!(r["regionLabel"],"pendant");assert_eq!(r["observations"][0]["state"],"fit-variation");
        assert_eq!(r["observations"][1]["state"],"held-agreement");
        assert_eq!(r["heldSourceAperture"]["bounds"],json!([40,10,60,30]));
        q["task"]["evidence"][2]["native"]["learnedInterpretation"]["windows"].as_array_mut().unwrap()
            .push(window("second",[0,0,20,20],"blue"));
        let actual=summarize(&q,&mut b,&c)?.unwrap();
        assert!(actual["regions"][0]["heldSourceAperture"].is_null());
        assert_eq!(actual["regions"][0]["observations"][1]["state"],"held-unobserved");Ok(())
    }
    #[test]fn complete_alternative_region_sets_ignore_array_order_and_reject_ambiguous_keys()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let pendant=json!({"regionLabel":"pendant","color":"silver","material":"metal"});
        let cloak=json!({"regionLabel":"cloak","color":"blue"});
        let mut window=json!({"complete":true,"alternatives":[
            {"value":{"details":[pendant,cloak]},"searchComplete":true,"independentlyAccepted":false},
            {"value":{"details":[cloak,pendant]},"searchComplete":true,"independentlyAccepted":false}]});
        let actual=keyed_agreement(&window,&mut b,&c)?;
        assert_eq!(actual.len(),2);
        assert_eq!(actual[&("/details/*/regionLabel".into(),"pendant".into())]["material"],"metal");
        let duplicate=window["alternatives"][1]["value"]["details"][1].clone();
        window["alternatives"][1]["value"]["details"].as_array_mut().unwrap().push(duplicate);
        let remaining=keyed_agreement(&window,&mut b,&c)?;
        assert_eq!(remaining.len(),1);
        assert!(remaining.contains_key(&("/details/*/regionLabel".into(),"cloak".into())));Ok(())
    }

}
