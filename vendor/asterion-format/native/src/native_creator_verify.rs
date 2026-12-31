//! Independently owned construction plans inspect and exercise the real
//! materialized file. Candidate claims cannot supply the observation, score,
//! frozen obligation set, or publication decision.
use super::*;
use ed25519_dalek::Signer;

fn bind(value:&Value,observed:&Value,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: exact independent input binding depth".into());}
    match value{
        Value::Object(fields)if fields.len()==1&&fields.contains_key("$observed")=>{
            let actual=observed.pointer(operative::field(value,"$observed")?).ok_or("E_EVIDENCE: frozen construction input is not actually observed")?;
            b.charge(crate::native_program::value_bytes(actual,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;Ok(actual.clone())
        },
        Value::Object(fields)=>Ok(Value::Object(fields.iter().map(|(name,value)|Ok((name.clone(),bind(value,observed,b,depth+1)?))).collect::<Result<_>>()?)),
        Value::Array(values)=>Ok(Value::Array(values.iter().map(|value|bind(value,observed,b,depth+1)).collect::<Result<_>>()?)),
        _=>Ok(value.clone()),
    }
}
fn public_candidate(candidate:&Value)->Value{
    let mut value=json!({"namespace":candidate["namespace"],"revision":candidate["revision"],"object":candidate["object"],"manifestChunk":candidate["manifestChunk"],
        "sha256":candidate["candidateSha256"],"bytes":candidate["candidateBytes"],"profile":candidate["profile"]});
    if let Some(studies)=candidate.get("clinicalStudies"){value["clinicalStudies"]=studies.clone();}
    value
}
pub(super) fn nonfatal(error:&dyn std::error::Error)->bool{
    let text=error.to_string();!["E_CANCELLED","E_RESOURCE_EXHAUSTED","E_LIMIT","E_PENDING","E_REVOKED"].iter().any(|prefix|text.starts_with(prefix))
}

const ORIGINAL_ROLES:[&str;8]=["geometry","morphology","semantic-identity","feature-relationships","materials","appearance","representations","construction"];
const ADDITIONAL_ROLES:[&str;5]=["articulation","clothing","weapons","equipment","voice"];
fn original_role(role:&str)->bool{ORIGINAL_ROLES.contains(&role)||ADDITIONAL_ROLES.contains(&role)}

// Inventory actual available source fragments without assuming a single
// Methodology taxonomy or a fixed mesh schema. Typed fields identify the
// preservation role; an unfamiliar field is still construction evidence.
fn field_role(name:&str)->Option<&'static str>{
    match name{
        "geometry"|"mesh"|"meshes"|"vertices"|"faces"|"topology"|"indices"|"normals"=>Some("geometry"),
        "anatomy"|"morphology"|"proportions"|"nativeShape"|"bodyShape"=>Some("morphology"),
        "identity"|"semanticIdentity"=>Some("semantic-identity"),
        "features"|"featureRelationships"|"correspondences"|"graph"|"relations"=>Some("feature-relationships"),
        "materials"|"material"|"textures"=>Some("materials"),
        "appearance"|"palette"|"colors"|"colours"=>Some("appearance"),
        "representations"|"illustrations"|"detailRoles"|"details"|"canonicalPlate"|"clinicalPlate"=>Some("representations"),
        "articulation"|"rig"|"rigging"|"skeleton"|"skinWeights"|"expressionControls"=>Some("articulation"),
        "clothing"|"outfits"|"garments"=>Some("clothing"),
        "weapons"=>Some("weapons"),"equipment"|"accessories"=>Some("equipment"),
        "voice"|"voiceSamples"|"vocalKnowledge"=>Some("voice"),
        _=>None,
    }
}
fn contextual_field(name:&str)->bool{
    matches!(name,"seed"|"instruction"|"context"|"pose"|"motion"|"animation"|"camera"|"lighting"|"background"|"environment"|"composition"|"artStyle"|"style"|"view")
}
fn meaningful(value:&Value)->bool{match value{
    Value::Null=>false,Value::Array(v)=>!v.is_empty(),Value::Object(v)=>!v.is_empty(),Value::String(v)=>!v.is_empty(),_=>true
}}
fn escaped(name:&str)->String{name.replace('~',"~0").replace('/',"~1")}
fn inventory_row(value:&Value,path:&str,role:&str,context:bool,out:&mut Vec<Value>,held:&mut u64,b:&mut Budget<'_>)->Result<()>{
    if !meaningful(value){return Ok(());}
    let resident=(path.len()as u64).checked_mul(2).and_then(|n|n.checked_add(1536)).ok_or("E_LIMIT: exact original fragment record")?;
    *held=(*held).checked_add(resident).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: complete original fragment inventory")?;
    let bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    b.charge(bytes.div_ceil(8)+1,0)?;
    out.push(json!({"sourcePointer":path,"role":role,"contextEligible":context,
        "digest":operative::digest("original-character-source-fragment",value)?,"nativeBytes":bytes}));
    Ok(())
}
fn has_typed_field(value:&Value,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: original context inspection depth".into());}
    match value{
        Value::Object(fields)=>{for(name,child)in fields{
            if (field_role(name).is_some()&&meaningful(child))||has_typed_field(child,b,depth+1)?{return Ok(true);}
        }Ok(false)},
        Value::Array(values)=>{for child in values{if has_typed_field(child,b,depth+1)?{return Ok(true);}}Ok(false)},
        _=>Ok(false)
    }
}
fn inventory_walk(value:&Value,path:&str,inherited:&str,context:bool,out:&mut Vec<Value>,held:&mut u64,b:&mut Budget<'_>,depth:u32)->Result<()>{
    b.branch()?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: original source inventory depth".into());}
    if !meaningful(value){return Ok(());}
    if let Some(fields)=value.as_object(){
        for (name,child) in fields{
            let path=format!("{path}/{}",escaped(name));
            let role=field_role(name);
            // Context may be retained rather than made intrinsic to K01,
            // but an explicitly typed identity/geometry/material/etc field
            // inside a context is still an available operative fragment.
            if let Some(role)=role{
                inventory_row(child,&path,role,false,out,held,b)?;
            }else if contextual_field(name){
                if has_typed_field(child,b,depth+1)?{inventory_walk(child,&path,inherited,true,out,held,b,depth+1)?;}
                else{inventory_row(child,&path,inherited,true,out,held,b)?;}
            }else if (child.is_object()&&inherited=="construction")||(child.is_array()&&has_typed_field(child,b,depth+1)?){
                inventory_walk(child,&path,inherited,context,out,held,b,depth+1)?;
            }else{inventory_row(child,&path,inherited,context,out,held,b)?;}
        }
    }else if let Some(items)=value.as_array(){
        if has_typed_field(value,b,depth+1)?{
            for(index,child)in items.iter().enumerate(){inventory_walk(child,&format!("{path}/{index}"),inherited,context,out,held,b,depth+1)?;}
        }else{inventory_row(value,path,inherited,context,out,held,b)?;}
    }else{inventory_row(value,path,inherited,context,out,held,b)?;}
    Ok(())
}
pub(super) fn original_inventory(native:&Value,b:&mut Budget<'_>)->Result<Value>{
    if native["schema"]!="asterion.retained-methodology-candidate/1"{return Err("E_EVIDENCE: exact retained original native source required".into());}
    let mut rows=Vec::new();let mut held=0u64;
    let candidate=native.pointer("/candidate/native").filter(|v|meaningful(v)).ok_or("E_EVIDENCE: original native construction is absent")?;
    inventory_walk(candidate,"/candidate/native","construction",false,&mut rows,&mut held,b,0)?;
    // These are actual retained native-result fields emitted by the owned
    // WP03/WP04 production contracts, not inferred from raster resemblance.
    // In particular, do not discard an analytic drawing, radiometric scene
    // construction, or voice identity simply because the K02 design itself
    // has no corresponding field. The independent selector decides which
    // Character operation proves preservation; producer internals and
    // scene-specific realization context remain separately retained.
    let objects=native.pointer("/realization/result/objects").and_then(Value::as_array).ok_or("E_EVIDENCE: actual original realization objects")?;
    for (index,row) in objects.iter().enumerate(){
        b.branch()?;
        let base=format!("/realization/result/objects/{index}/payload");
        let payload=&row["payload"];
        let kind=operative::field(row,"type")?;
        match kind{
            "owned:E03-construction"=>{
                let asset=&payload["asset"];
                if !meaningful(asset){return Err("E_EVIDENCE: actual original E03 native asset is absent".into());}
                inventory_row(asset,&format!("{base}/asset"),"geometry",false,&mut rows,&mut held,b)?;
            },
            "owned:E01-construction"=>{
                if let Some(value)=payload.get("native").filter(|v|meaningful(v)){
                    inventory_row(value,&format!("{base}/native"),"representations",false,&mut rows,&mut held,b)?;
                }
                if let Some(value)=payload.get("sourceNativeConstruction").and_then(|v|v.get("nativeConstruction")).filter(|v|meaningful(v)){
                    inventory_walk(value,&format!("{base}/sourceNativeConstruction/nativeConstruction"),"construction",false,&mut rows,&mut held,b,0)?;
                }
            },
            "owned:E02-construction"=>{
                if let Some(value)=payload.get("physical").filter(|v|meaningful(v)){
                    // Scene cameras/lights are not intrinsic identity, but
                    // explicit geometry, material and appearance inside the
                    // actual physical construction must not be discarded.
                    inventory_walk(value,&format!("{base}/physical"),"construction",true,&mut rows,&mut held,b,0)?;
                }
                if let Some(value)=payload.get("nativeConstruction").and_then(|v|v.get("nativeConstruction")).filter(|v|meaningful(v)){
                    inventory_walk(value,&format!("{base}/nativeConstruction/nativeConstruction"),"construction",false,&mut rows,&mut held,b,0)?;
                }
            },
            "owned:visual-construction"|"owned:E04-construction"=>{
                if let Some(value)=payload.get("nativeConstruction").and_then(|v|v.get("nativeConstruction")).filter(|v|meaningful(v)){
                    inventory_walk(value,&format!("{base}/nativeConstruction/nativeConstruction"),"construction",false,&mut rows,&mut held,b,0)?;
                }
                if kind=="owned:E04-construction"{
                    if let Some(value)=payload.get("motionConstruction").filter(|v|meaningful(v)){
                        // Particular animation trajectories remain context;
                        // embedded typed rig/geometry/appearance evidence is
                        // intrinsic where available.
                        inventory_walk(value,&format!("{base}/motionConstruction"),"construction",true,&mut rows,&mut held,b,0)?;
                    }
                }
            },
            "owned:E06-construction"=>{
                for field in ["identity","audio"]{
                    if let Some(value)=payload.get(field).filter(|v|meaningful(v)){
                        inventory_row(value,&format!("{base}/{field}"),"voice",false,&mut rows,&mut held,b)?;
                    }
                }
            },
            _=>{}
        }
    }
    if rows.is_empty(){return Err("E_EVIDENCE: original construction inventory is empty".into());}
    Ok(json!({"schema":"asterion.original-character-source-inventory/1","rows":rows,
        "completeNativeEnvelopeRetained":true,"claimsCanonicalTruth":false}))
}

// Coverage may use one enclosing comparison or several actual descendant
// comparisons. Every present descendant must be accounted for. A source
// role that is present cannot be excused as unavailable.
struct CoverageIndex{all:BTreeSet<String>,roles:BTreeMap<String,BTreeSet<String>>}
impl CoverageIndex{
    fn new(bindings:&[Value],b:&mut Budget<'_>)->Result<Self>{
        let mut index=Self{all:BTreeSet::new(),roles:BTreeMap::new()};let mut held=0u64;
        for row in bindings{
            let pointer=operative::field(row,"sourcePointer")?;let role=operative::field(row,"role")?;
            let extent=(pointer.len()as u64).checked_mul(2).and_then(|n|n.checked_add(role.len()as u64+256)).ok_or("E_LIMIT: preservation pointer index")?;
            held=held.checked_add(extent).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: preservation pointer index")?;
            b.charge(extent.div_ceil(8)+1,0)?;
            index.all.insert(pointer.to_owned());index.roles.entry(role.to_owned()).or_default().insert(pointer.to_owned());
        }
        Ok(index)
    }
    fn paths(&self,role:&str)->Option<&BTreeSet<String>>{if role=="construction"{Some(&self.all)}else{self.roles.get(role)}}
}
fn covered(value:&Value,path:&str,role:&str,bindings:&CoverageIndex,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.branch()?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: original fragment coverage depth".into());}
    if !meaningful(value){return Ok(true);}
    // Unfamiliar construction fields accept any actual independent role;
    // typed fields only accept the matching role, exactly as before.
    let Some(paths)=bindings.paths(role)else{return Ok(false)};
    let log=u64::from(usize::BITS-paths.len().max(1).leading_zeros());
    b.charge((path.len()as u64+1).checked_mul(u64::from(depth)+2).and_then(|n|n.checked_mul(log)).ok_or("E_LIMIT: source coverage lookup work")?,0)?;
    if paths.contains(path)||path.match_indices('/').any(|(i,_)|paths.contains(&path[..i])){return Ok(true);}
    let prefix=format!("{path}/");
    if !paths.range(prefix.clone()..).next().is_some_and(|pointer|pointer.starts_with(&prefix)){return Ok(false);}
    match value{
        Value::Object(fields)=>{for(name,child)in fields{
            if !covered(child,&format!("{path}/{}",escaped(name)),role,bindings,b,depth+1)?{return Ok(false);}
        }Ok(true)},
        Value::Array(values)=>{for(index,child)in values.iter().enumerate(){
            if !covered(child,&format!("{path}/{index}"),role,bindings,b,depth+1)?{return Ok(false);}
        }Ok(true)},
        _=>Ok(false)
    }
}
pub(super) fn original_source_coverage(native:&Value,plan:&Value,b:&mut Budget<'_>)->Result<Value>{
    let inventory=original_inventory(native,b)?;
    let policy=&plan["originalPreservation"];
    let rows=inventory["rows"].as_array().ok_or("E_INTEGRITY: original native fragment inventory")?;
    let bindings=policy["bindings"].as_array().ok_or("E_EVALUATION: independently frozen original bindings")?;
    let bindings=CoverageIndex::new(bindings,b)?;
    let mut contexts=BTreeMap::<String,&Value>::new();let mut held_context=0u64;
    if let Some(dispositions)=policy.get("retainedContext"){
        let entries=dispositions.as_array().ok_or("E_EVALUATION: independent context dispositions")?;
        for entry in entries{
            b.branch()?;let path=operative::field(entry,"sourcePointer")?;
            held_context=held_context.checked_add(path.len()as u64+256).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: complete context dispositions")?;
            if operative::field(entry,"reason")?.trim().is_empty()||contexts.insert(path.to_owned(),entry).is_some(){
                return Err("E_EVALUATION: exact independently justified context disposition".into());
            }
        }
    }
    let mut witnesses=Vec::new();let mut held_witnesses=0u64;
    for row in rows{
        b.branch()?;let path=operative::field(row,"sourcePointer")?;let role=operative::field(row,"role")?;
        let actual=native.pointer(path).ok_or("E_INTEGRITY: original fragment inventory no longer resolves")?;
        let context=contexts.remove(path);
        let disposition=if covered(actual,path,role,&bindings,b,0)?{
            if context.is_some(){return Err("E_EVALUATION: original fragment has conflicting operative and context dispositions".into());}
            "operative-comparison"
        }else if let Some(entry)=context{
            if row["contextEligible"]!=true||entry["sourceDigest"]!=row["digest"]{
                return Err("E_EVALUATION: actual intrinsic source fragment cannot be excused as contextual or substituted".into());
            }
            "retained-context"
        }else{return Err(format!("E_PENDING: original source fragment lacks complete independent operative coverage: {path} ({role})").into());};
        if disposition=="operative-comparison"&&role!="construction"&&policy["unavailable"].get(role).is_some(){
            return Err("E_EVALUATION: actual original source role cannot be declared unavailable".into());
        }
        let mut witness=row.clone();witness["disposition"]=json!(disposition);
        if let Some(entry)=context{witness["reason"]=entry["reason"].clone();}
        let extent=crate::native_program::value_bytes(&witness,b.limits.memory_bytes,0)?;
        held_witnesses=held_witnesses.checked_add(extent.checked_mul(2).ok_or("E_LIMIT: source coverage witness")?)
            .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: complete source coverage witnesses")?;
        witnesses.push(witness);
    }
    if !contexts.is_empty(){return Err("E_EVALUATION: context disposition refers to a nonexistent original fragment".into());}
    Ok(json!({"schema":"asterion.original-character-source-coverage/1","complete":true,"fragments":witnesses,
        "sourceRoot":operative::digest("native-retained-methodology-candidate",native)?,
        "planDigest":operative::digest("owned-construction-plan",plan)?,
        "sourceInventoryDigest":operative::digest("original-character-source-inventory",&inventory)?,
        "independentOperativeComparisonRequired":true}))
}

fn original_pointer(path:&str)->bool{
    path=="/candidate/native"||path.starts_with("/candidate/native/")||path.starts_with("/realization/result/objects/")
}

// The frozen reviewer authors the source-to-operative-output bindings before
// construction. No producer-chosen receipt or retained source root suffices.
fn original_selector(path:&str)->bool{
    path.starts_with("/candidateProfile/data/constructionIdentityMap/")||
        path.starts_with("/candidateProfile/content/")||
        path.starts_with("/candidateProfile/data/character/representations/")||
        matches!(path,"/candidate/object"|"/candidate/namespace"|"/identity")
}
fn original_plan(plan:&Value,b:&mut Budget<'_>)->Result<()>{

    let bindings=plan["originalPreservation"]["bindings"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_PENDING: frozen original preservation needs actual source-to-operation comparisons")?;
    let unavailable=plan["originalPreservation"]["unavailable"].as_object()
        .ok_or("E_EVALUATION: original preservation must explicitly account for unavailable source roles")?;
    let tasks=plan["tasks"].as_array().ok_or("E_EVALUATION: actual preservation tasks")?;
    let mut roles=BTreeSet::new();let mut seen=BTreeSet::new();let mut held=0u64;
    let mut task_index=BTreeMap::new();
    for task in tasks{
        b.charge(1,0)?;let id=operative::field(task,"id")?;
        held=held.checked_add(128).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: original task index")?;
        if task_index.insert(id,task).is_some(){return Err("E_EVALUATION: repeated frozen preservation task".into());}
    }
    for row in bindings{
        b.branch()?;let role=operative::field(row,"role")?;let source=operative::field(row,"sourcePointer")?;
        let output=operative::field(row,"outputPointer")?;let task_id=operative::field(row,"task")?;
        held=held.checked_add(256).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: original preservation bindings")?;
        let task=*task_index.get(task_id).ok_or("E_EVALUATION: original preservation task is not frozen")?;
        let operation=operative::field(task,"operation")?;
        if !original_role(role)||!original_pointer(source)||!output.starts_with('/')||
            !operation.starts_with("character.")||!seen.insert((role,source,task_id,output))||
            task["inputBindings"].as_object().is_some_and(|m|m.values().any(|v|v.as_str().is_none_or(|p|!original_selector(p)))){
            return Err("E_EVALUATION: original preservation must exercise the independent Character, not echo the original evidence".into());
        }
        if role=="geometry"&&(operation!="character.geometry"||!(output=="/native"||output.starts_with("/native/"))){
            return Err("E_EVALUATION: original geometry must be compared with the actual owned Character geometry operation".into());
        }
        if row.get("identities").is_some_and(|v|!v.is_object()){return Err("E_TYPE: explicit local identity relocation map".into());}
        if let Some(correspondence)=row.get("correspondence").filter(|v|!v.is_null()){super::correspondence::validate(correspondence,b)?;}
        roles.insert(role);
    }
    for (role,reason) in unavailable{
        if !original_role(role)||roles.contains(role.as_str())||reason.as_str().is_none_or(str::is_empty){
            return Err("E_EVALUATION: conflicting or unexplained original source scope".into());
        }
        roles.insert(role.as_str());
    }
    if ORIGINAL_ROLES.iter().any(|role|!roles.contains(role)){
        return Err("E_PENDING: every original Character source role requires a comparison or explicit unavailable-source finding".into());
    }
    Ok(())
}

fn relocate_original(value:&Value,identities:&BTreeMap<String,String>,b:&mut Budget<'_>,depth:u32)->Result<Value>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: original Character fragment relocation depth".into());}
    Ok(match value{
        Value::String(s)=>Value::String(identities.get(s).unwrap_or(s).clone()),
        Value::Array(a)=>Value::Array(a.iter().map(|v|relocate_original(v,identities,b,depth+1)).collect::<Result<_>>()?),
        Value::Object(o)=>{
            let mut result=serde_json::Map::new();
            for(k,v)in o{
                if result.insert(identities.get(k).unwrap_or(k).clone(),relocate_original(v,identities,b,depth+1)?).is_some(){
                    return Err("E_IDENTITY: original semantic relocation merged distinct fields".into());
                }
            }
            Value::Object(result)
        },
        _=>value.clone()
    })
}

fn original_preservation(state:&Value,profile:&Value,b:&mut Budget<'_>)->Result<Value>{
    let Some(source)=state["sourceEvidence"].as_array().into_iter().flatten()
        .find(|row|row["epistemic"]=="retained-original-native-construction")else{return Ok(Value::Null);};
    let resolved=effective_plan(state);
    original_plan(resolved,b)?;
    let native=&source["native"];let candidate=&state["candidate"];
    if operative::digest("native-retained-methodology-candidate",native)?!=source["root"]{
        return Err("E_INTEGRITY: original native evidence digest changed".into());
    }
    let coverage=original_source_coverage(native,resolved,b)?;
    check_original_exercise_inputs(resolved,native,b)?;
    if state["originalSourceCoverage"]!=coverage{return Err("E_INTEGRITY: original source coverage changed after construction".into());}
    let identity_map=profile.pointer("/payload/data/constructionIdentityMap").and_then(Value::as_object)
        .ok_or("E_INCOMPLETE: actual independent Character local identity map")?;
    let plan=&resolved["originalPreservation"];
    let mut comparisons=Vec::new();let mut comparison_bytes=0u64;
    let mut observed_tasks=BTreeMap::<&str,&Value>::new();let mut observed_bytes=0u64;
    for observation in state["observations"].as_array().into_iter().flatten(){
        b.charge(1,0)?;
        if observation["completed"]!=true||observation["actualCandidateRevision"]!=candidate["revision"]{continue;}
        let task=operative::field(observation,"task")?;
        observed_bytes=observed_bytes.checked_add(128).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: original preservation observation index")?;
        if let Some(existing)=observed_tasks.insert(task,observation){
            if existing["result"]!=observation["result"]{return Err("E_EVIDENCE: conflicting complete original preservation observations".into());}
        }
    }
    for row in plan["bindings"].as_array().ok_or("E_EVALUATION: frozen original comparisons")?{
        b.branch()?;
        let original=native.pointer(operative::field(row,"sourcePointer")?).filter(|v|!v.is_null())
            .ok_or("E_EVIDENCE: independently declared original source fragment is absent")?;
        let task=*observed_tasks.get(operative::field(row,"task")?).ok_or("E_INCOMPLETE: exact staged Character was not exercised for original preservation")?;
        let observed=task["result"]["result"].pointer(operative::field(row,"outputPointer")?)
            .ok_or("E_EVIDENCE: original preservation output was not observed")?;
        let mut identities=BTreeMap::new();let mut targets=BTreeSet::new();
        if let Some(map)=row["identities"].as_object(){for(old,key)in map{
            let target=key.as_str().and_then(|k|identity_map.get(k)).and_then(Value::as_str)
                .ok_or("E_IDENTITY: original relocation is not bound to the actual Character profile")?;
            if !target.starts_with(&format!("{}:",operative::field(candidate,"namespace")?))||!targets.insert(target){
                return Err("E_IDENTITY: original relocation must be bijective and target-owned".into());
            }
            identities.insert(old.clone(),target.to_owned());
        }}
        let bytes=crate::native_program::value_bytes(original,b.limits.memory_bytes,0)?;
        if bytes.checked_mul(4).is_none_or(|n|n>b.limits.memory_bytes){
            return Err("E_RESOURCE_EXHAUSTED: original fragment comparison workspace".into());
        }
        b.charge(bytes.div_ceil(8)+1,0)?;
        let expected=relocate_original(original,&identities,b,0)?;
        let expected_digest=operative::digest("original-character-operative-fragment",&expected)?;
        let actual_digest=operative::digest("original-character-operative-fragment",observed)?;
        let correspondence=if let Some(policy)=row.get("correspondence").filter(|v|!v.is_null()){
            super::correspondence::compare(&expected,observed,policy,b)?
        }else{Value::Null};
        let equal=if correspondence.is_null(){expected_digest==actual_digest}else{correspondence["equal"]==true&&correspondence["completeSourceCoverage"]==true};
        let receipt=json!({"role":row["role"],"sourcePointer":row["sourcePointer"],"task":row["task"],"outputPointer":row["outputPointer"],
            "expectedDigest":expected_digest,"actualDigest":actual_digest,"correspondence":correspondence,"equal":equal});
        let extent=crate::native_program::value_bytes(&receipt,b.limits.memory_bytes,0)?;
        comparison_bytes=comparison_bytes.checked_add(extent.checked_mul(2).ok_or("E_LIMIT: original preservation receipt")?)
            .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: complete original preservation receipt")?;
        comparisons.push(receipt);
    }
    let complete=comparisons.iter().all(|r|r["equal"]==true);
    Ok(json!({"schema":"asterion.original-character-operative-preservation/1","sourceRoot":source["root"],
        "candidateRevision":candidate["revision"],"candidateSha256":candidate["candidateSha256"],"comparisons":comparisons,
        "unavailableSourceRoles":plan["unavailable"],"sourceCoverage":coverage,"resolvedPlanDigest":state["originalResolvedPlanDigest"],"complete":complete,"independentReviewRequired":true}))
}

fn correspondence_evidence(reviewer:&NativeSession,plan:&Value,b:&mut Budget<'_>)->Result<()>{
    let mut verified=BTreeSet::new();let mut held=0u64;
    for row in plan["originalPreservation"]["bindings"].as_array().into_iter().flatten(){
        if let Some(policy)=row.get("correspondence").filter(|v|!v.is_null()){
            super::correspondence::validate(policy,b)?;
            for root in super::correspondence::evidence_roots(policy)?{
                b.charge(1,0)?;
                if verified.contains(&root){continue;}
                if !reviewer.source.reader.manifest().manifest.evidence_roots.contains(&root){
                    return Err("E_EVIDENCE: correspondence evidence must belong to the independently signed reviewer".into());
                }
                reviewer.source.reader.reference(root)?;
                held=held.checked_add(128).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: reviewer root index")?;
                verified.insert(root);
            }
        }
    }
    Ok(())
}
fn independent_measurement_binding(task:&Value)->Result<()>{
    let Some(binding)=task.get("independentMeasurement")else{return Ok(());};
    if binding.as_object().is_none_or(|fields|fields.len()!=2||!fields.contains_key("object")||!fields.contains_key("digest"))||
        task["inputs"].as_object().is_none_or(|m|!m.is_empty())||
        (!task["inputBindings"].is_null()&&task["inputBindings"].as_object().is_none_or(|m|!m.is_empty())){
        return Err("E_EVALUATION: measured exercises bind an exact independent observation, not candidate-derived or caller-supplied values".into());
    }
    SemanticId::from_str(operative::field(binding,"object")?)?;
    Digest::from_str(operative::field(binding,"digest")?)?;
    Ok(())
}
fn review_groups_bounded(value:&Value,maximum:usize)->Result<BTreeSet<String>>{
    let rows=value.as_array().filter(|rows|!rows.is_empty()&&rows.len()<=maximum).ok_or("E_EVIDENCE: actual independent source groups")?;
    let groups=rows.iter().map(|v|v.as_str().filter(|s|!s.is_empty()).map(str::to_owned)
        .ok_or_else(||"E_EVIDENCE: nonempty independent source lineage".into())).collect::<Result<BTreeSet<_>>>()?;
    if groups.len()!=rows.len(){return Err("E_EVIDENCE: duplicated independent source groups".into());}
    Ok(groups)
}
fn review_groups(value:&Value)->Result<BTreeSet<String>>{review_groups_bounded(value,256)}
fn independent_lineage(record:&Value,requirement:&Value,protected:&Value)->Result<()>{
    let groups=review_groups(&record["groups"])?;
    let forbidden=review_groups_bounded(&requirement["constructionGroups"],65536)?;
    if !groups.is_disjoint(&forbidden)||protected.as_array().is_none_or(|rows|groups.iter().any(|g|!rows.iter().any(|r|r==g))){
        return Err("E_EVIDENCE: independent mechanism observation overlaps construction or is outside frozen protected source groups".into());
    }
    let roots=review_groups(&record["sourceRoots"])?;
    for root in &roots{
        Digest::from_str(root)?;
        if requirement["sourceRoots"].as_array().is_some_and(|rows|rows.iter().any(|v|v==root))||
            requirement["measurementSourceRoots"].as_array().is_some_and(|rows|rows.iter().any(|v|v==root))||
            forbidden.contains(&format!("native-measurement-root:{root}")){
            return Err("E_EVIDENCE: independent measurement reuses an actual induction source root".into());
        }
    }
    Ok(())
}

impl NativeSession{
    /// Load the sealed measurement from the actual independently owned signed
    /// package only after the private candidate is materialized. Neither the
    /// constructor nor its discovery provider receives the held-out answer.
    pub(super) fn creator_independent_measurement(&self,configuration:&Value,state:&Value,task:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
        let requirement=state["inductionRequirements"].as_array().into_iter().flatten().find(|r|r["task"]==task["id"]);
        if task.get("independentMeasurement").is_none(){
            if requirement.is_some(){return Err("E_EVALUATION: measured exercise is missing its frozen independent reference".into());}
            return Ok(None);
        }
        let requirement=requirement.ok_or("E_EVALUATION: independent measured exercise has no actual induced operation binding")?;
        independent_measurement_binding(task)?;
        if requirement["independentMeasurement"]!=task["independentMeasurement"]{return Err("E_INTEGRITY: independent measurement binding changed".into());}
        let evaluator=&configuration["evaluator"];
        let (reviewer,_reservation)=self.creator_child(Path::new(operative::field(evaluator,"file")?),operative::field(evaluator,"revision")?,configuration,b,None)?;
        if reviewer.source.namespace()!=evaluator["namespace"]||reviewer.source.namespace()==self.source.namespace()||
            reviewer.source.namespace()==state["candidate"]["namespace"]{
            return Err("E_EVALUATION: independent measurement authority changed".into());
        }
        let binding=&task["independentMeasurement"];
        let id=SemanticId::from_str(operative::field(binding,"object")?)?;
        if id.namespace.to_string()!=reviewer.source.namespace()||binding["object"]==evaluator["planObject"]{
            return Err("E_EVIDENCE: independently signed measurement must be an actual distinct reviewer record".into());
        }
        let record=reviewer.source.record("objects",&id.to_string(),b)?.ok_or("E_EVIDENCE: frozen independent measurement record unavailable")?;
        let digest=operative::digest("native-creator-evidence-record",&record)?;
        let measured=&record["payload"];
        if binding["digest"]!=digest||measured["schema"]!="asterion.independent-mechanism-observation/1"||
            measured["mechanism"]!=requirement["observationIdentity"]||measured["derivative"]!=state["request"]["derivative"]||
            measured["measurementScope"]!=requirement["measurementScope"]||measured["rightsReceipt"].as_str().is_none_or(str::is_empty)||
            !measured["observationReceipt"].is_object()||!measured["input"].is_object()||!measured["output"].is_object(){
            return Err("E_EVIDENCE: actual independent measurement and exact contract scope required".into());
        }
        independent_lineage(measured,requirement,&state["plan"]["protectedGroups"])?;
        let input_digest=operative::digest("independent-mechanism-input",&measured["input"])?;
        if requirement["constructionInputDigests"].as_array().is_none_or(|rows|rows.iter().any(|v|v.as_str()==Some(input_digest.as_str()))){
            return Err("E_EVIDENCE: independent exercise repeats an induction input".into());
        }
        // Retain expected values only in this bounded local comparison. The
        // operational learning journal gets a digest, not protected truth.
        let extent=crate::native_program::value_bytes(measured,b.limits.memory_bytes,0)?;
        if extent>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0)||extent>b.limits.memory_bytes/8{
            return Err("E_RESOURCE_EXHAUSTED: independent measured truth extent".into());
        }
        Ok(Some(json!({"recordDigest":digest,"inputDigest":input_digest,"reference":binding,
            "groups":measured["groups"],"sourceRoots":measured["sourceRoots"],"input":measured["input"],"output":measured["output"],
            "scope":requirement["measurementScope"]})))
    }
}

fn validate_tasks(tasks:&[Value],request:&Value,configuration:&Value,b:&mut Budget<'_>)->Result<()>{
    if tasks.is_empty()||tasks.len()as u64>configuration["maximumTasks"].as_u64().unwrap_or(0){
        return Err("E_RESOURCE: actual bounded independent task frontier".into());
    }
        let mut ids=BTreeSet::new();
        let mut identity_bytes=0u64;
        for task in tasks{
            b.charge(1,0)?;let id=operative::field(task,"id")?;
            // The unique-ID index consumes working memory proportional to
            // actual admitted tasks, not the declared maximum. Reject only
            // a real budget excess; a larger signed roster is not invalid.
            identity_bytes=identity_bytes.checked_add(u64::try_from(id.len())?.saturating_add(128))
                .filter(|bytes|*bytes<=b.limits.memory_bytes/8)
                .ok_or("E_RESOURCE_EXHAUSTED: exact independent task identity index")?;
            if !ids.insert(id)||task["derivative"]!=request["derivative"]||task["operation"].as_str().is_none_or(str::is_empty)||!task["inputs"].is_object()||task.get("seed").is_none(){
                return Err("E_EVALUATION: each frozen construction task needs its own actual operation, derivative, seed and input".into());
            }
            independent_measurement_binding(task)?;
            super::downstream::validate_task(task,configuration,b)?;
            for bound in ["maximumWork","memoryBytes","maximumDepth","maximumBranches"]{
                if task[bound].as_u64().is_none_or(|value|value==0){return Err("E_RESOURCE: frozen construction task bounds must be explicit and positive".into());}
            }
        }

    Ok(())
}
pub(super) fn effective_plan(state:&Value)->&Value{
    state.get("originalResolvedPlan").filter(|plan|plan.is_object()).unwrap_or(&state["plan"])
}
fn selector_contract(reviewer:&NativeSession,selector:&Value,b:&mut Budget<'_>)->Result<()>{
    let operation=operative::field(selector,"operation")?;
    let export=reviewer.source.reader.manifest().manifest.exports.get(operation).ok_or("E_EVALUATION: actual independently owned original exercise selector")?;
    let row=reviewer.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_EVALUATION: source-specific selector mechanism is absent")?;
    let contract:operative::contracts::Contract=serde_json::from_value(row["payload"]["contract"].clone())?;
    if export.object.namespace.to_string()!=reviewer.source.namespace()||!contract.effects.is_empty()||
        !contract.inputs.contains_key(operative::field(selector,"requestRole")?)||
        !contract.outputs.contains_key(operative::field(selector,"resultRole")?)||selector.get("seed").is_none(){
        return Err("E_EVALUATION: original exercise selection must use an actual owned pure mechanism and declared ports".into());
    }
    Ok(())
}
fn contains_exact_fragment(value:&Value,fragment:&Value,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;if depth>b.limits.depth{return Err("E_RESOURCE_EXHAUSTED: original exercise input inspection depth".into());}
    if value==fragment{return Ok(true);}
    match value{
        Value::Object(fields)=>{for child in fields.values(){if contains_exact_fragment(child,fragment,b,depth+1)?{return Ok(true);}}Ok(false)},
        Value::Array(values)=>{for child in values{if contains_exact_fragment(child,fragment,b,depth+1)?{return Ok(true);}}Ok(false)},
        _=>Ok(false)
    }
}
pub(super) fn check_original_exercise_inputs(plan:&Value,native:&Value,b:&mut Budget<'_>)->Result<()>{
    let tasks=plan["tasks"].as_array().ok_or("E_EVALUATION: actual original preservation tasks")?;
    let mut indexed=BTreeMap::new();let mut held=0u64;
    for task in tasks{
        b.charge(1,0)?;let id=operative::field(task,"id")?;
        held=held.checked_add(128).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: original exercise task index")?;
        if indexed.insert(id,task).is_some(){return Err("E_EVALUATION: repeated original exercise task".into());}
    }
    for row in plan["originalPreservation"]["bindings"].as_array().ok_or("E_EVALUATION: original preservation bindings")?{
        b.branch()?;let original=native.pointer(operative::field(row,"sourcePointer")?).ok_or("E_EVIDENCE: selected original fragment is absent")?;
        // Numeric test parameters and short names are legitimate independent
        // probes. Passing the actual nonempty structured expected answer to
        // the candidate is not independent preservation testing.
        if (original.is_object()||original.is_array())&&meaningful(original){
            let task=*indexed.get(operative::field(row,"task")?).ok_or("E_EVALUATION: actual preservation task")?;
            if contains_exact_fragment(&task["inputs"],original,b,0)?{
                return Err("E_EVALUATION: preservation exercise supplied the original structured answer as an input".into());
            }
        }
    }
    Ok(())
}
fn selected_original_plan(base:&Value,selection:&Value,source_root:&Value,configuration:&Value,request:&Value,b:&mut Budget<'_>)->Result<Value>{
    if selection["schema"]!="asterion.original-character-review-selection/1"||selection["sourceRoot"]!=*source_root||
        selection["templateDigest"]!=operative::digest("owned-construction-plan",base)?||
        selection["independentlyAccepted"]!=false||
        selection.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"schema"|"sourceRoot"|"templateDigest"|"tasks"|"preservation"|"independentlyAccepted"))){
        return Err("E_INTEGRITY: independent original exercise selector changed source, template or acceptance authority".into());
    }
    let mut resolved=base.clone();
    let additional=selection["tasks"].as_array().ok_or("E_EVALUATION: actual selected original preservation exercises")?;
    let tasks=resolved["tasks"].as_array_mut().ok_or("E_EVALUATION: base independent tasks")?;
    tasks.extend(additional.iter().cloned());
    validate_tasks(tasks,request,configuration,b)?;
    if selection["preservation"].as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"bindings"|"unavailable"|"retainedContext"))){
        return Err("E_EVALUATION: actual selected source-preservation policy".into());
    }
    resolved["originalPreservation"]=selection["preservation"].clone();
    original_plan(&resolved,b)?;
    Ok(resolved)
}

impl NativeSession{
    // Resolve only the source-specific portion of a signed independent
    // reviewer template. The actual operation receives the original native
    // source, not a proposed candidate. It cannot change the approved review
    // authority, obligations, ordinary tasks, bounds or protected groups.
    pub(super) fn creator_select_original_plan(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<bool>{
        let Some(source)=state["sourceEvidence"].as_array().into_iter().flatten().find(|row|row["epistemic"]=="retained-original-native-construction")else{return Ok(true);};
        let selector=&state["plan"]["originalPreservation"]["selector"];
        if selector.is_null(){
            if state["originalSourceCoverage"]["complete"]==true&&state["originalSourceCoverage"]["sourceRoot"]==source["root"]&&
                state["originalSourceCoverage"]["planDigest"]==state["planDigest"]{return Ok(true);}
            let coverage=original_source_coverage(&source["native"],&state["plan"],b)?;
            check_original_exercise_inputs(&state["plan"],&source["native"],b)?;
            if state["originalSourceCoverage"].is_object()&&state["originalSourceCoverage"]!=coverage{return Err("E_INTEGRITY: original preservation scope changed".into());}
            state["originalSourceCoverage"]=coverage;return Ok(true);
        }
        if state["originalResolvedPlan"].is_object(){
            let digest=operative::digest("original-character-resolved-review-plan",&state["originalResolvedPlan"])?;
            if state["originalResolvedPlanDigest"]!=digest||state["originalPlanSelection"]["sourceRoot"]!=source["root"]||
                state["originalPlanSelection"]["templateDigest"]!=state["planDigest"]||state["originalPlanSelection"]["receipt"].is_null(){
                return Err("E_INTEGRITY: actual independently selected original review plan changed".into());
            }
            return Ok(true);
        }
        let evaluator=&configuration["evaluator"];
        let (reviewer,_reservation)=self.creator_child(Path::new(operative::field(evaluator,"file")?),operative::field(evaluator,"revision")?,configuration,b,None)?;
        if reviewer.source.namespace()!=evaluator["namespace"]||reviewer.source.namespace()==self.source.namespace()||
            reviewer.source.namespace()==state["request"]["objective"]["namespace"]{
            return Err("E_EVALUATION: source exercise selector must be independently owned".into());
        }
        selector_contract(&reviewer,selector,b)?;
        let inventory=original_inventory(&source["native"],b)?;
        let request=json!({"schema":"asterion.original-character-review-request/1","sourceRoot":source["root"],"source":source["native"],
            "inventory":inventory,"templateDigest":state["planDigest"],"targetIdentity":state["request"]["identity"],
            "targetNamespace":state["request"]["objective"]["namespace"],"derivative":"K01"});
        let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: independent original source selection workspace")?;
        let _memory=self.reserve_external(extent)?;
        let mut inputs=serde_json::Map::new();inputs.insert(operative::field(selector,"requestRole")?.to_owned(),request);
        let result=self.creator_call(&reviewer,&json!({"operation":selector["operation"],"revision":evaluator["revision"],
            "inputs":inputs,"seed":selector["seed"]}),configuration,b,cancel)?;
        reviewer.check_output_retention(&result["dependencies"],"local",cancel)?;
        let selection=result["result"].get(operative::field(selector,"resultRole")?).ok_or("E_EVALUATION: original exercise selector result port")?;
        let resolved=selected_original_plan(&state["plan"],selection,&source["root"],configuration,&state["request"],b)?;
        correspondence_evidence(&reviewer,&resolved,b)?;
        let coverage=original_source_coverage(&source["native"],&resolved,b)?;
        check_original_exercise_inputs(&resolved,&source["native"],b)?;
        let digest=operative::digest("original-character-resolved-review-plan",&resolved)?;
        let selection_record=json!({"sourceRoot":source["root"],"templateDigest":state["planDigest"],"selector":selector,
            "reviewer":evaluator["revision"],"receipt":result["receipt"],"selectionDigest":operative::digest("original-character-review-selection",selection)?});
        state["originalResolvedPlanDigest"]=json!(digest);state["originalResolvedPlan"]=resolved;
        state["originalPlanSelection"]=selection_record;
        state["originalSourceCoverage"]=coverage;
        // The signed work journal commits the actual selection before any
        // fitting or production invocation. A resumed job reuses it exactly.
        Ok(false)
    }

    fn open_creator_plan(&self,configuration:&Value,b:&mut Budget<'_>)->Result<(NativeSession,memory::Reservation,Value,String)>{
        let evaluator=&configuration["evaluator"];let namespace=operative::field(evaluator,"namespace")?;
        if namespace==self.source.namespace(){
            return Err("E_EVALUATION: actual construction reviewer must be independently owned from producer".into());
        }
        let revision=operative::field(evaluator,"revision")?;
        let(session,memory)=self.creator_child(Path::new(operative::field(evaluator,"file")?),revision,configuration,b,None)?;
        if session.source.namespace()!=namespace||session.source.revision()!=revision||session.source.reader.authority()!=AuthorityState::Authorized{
            return Err("E_STALE: frozen reviewer differs from its exact authorized signed revision".into());
        }
        let object=operative::field(evaluator,"planObject")?;
        let row=session.source.record("objects",object,b)?.ok_or("E_EVALUATION: actual frozen independent construction plan is absent")?;
        let plan=row["payload"].clone();
        // An in-file plan cannot contain the final revision of the file
        // that signs it. Resolve only the special self token against the
        // already opened, independently pinned owner and actual plan row.
        if SemanticId::from_str(object)?.namespace.to_string()!=namespace||row["id"]!=object||
            (plan["verifier"]!="self"&&plan["verifier"]!=revision){
            return Err("E_EVALUATION: signed reviewer plan does not bind its exact owner and opened revision".into());
        }
        let digest=operative::digest("owned-construction-plan",&plan)?;
        Ok((session,memory,plan,digest))
    }
    pub(super) fn creator_plan_status(&self,configuration:&Value,b:&mut Budget<'_>)->Result<Value>{
        let(session,_memory,plan,digest)=self.open_creator_plan(configuration,b)?;
        let mut result=json!({"protocol":"asterion.native-creator-review-plan/1","namespace":session.source.namespace(),"revision":session.source.revision(),
            "object":configuration["evaluator"]["planObject"],"planDigest":digest,"approved":configuration["approvedPlanDigest"]==digest,
            "successorBehaviorFrozen":plan["successor"]["behaviorDelta"].is_object(),"publicationPerformed":false});
        b.output(&result)?;result["budget"]=b.receipt();Ok(result)
    }
    pub(super) fn creator_plan(&self,configuration:&Value,request:&Value,b:&mut Budget<'_>)->Result<(Value,String)>{
        let evaluator=&configuration["evaluator"];
        if evaluator["namespace"]==target(configuration,request)?["namespace"]{
            return Err("E_EVALUATION: actual construction reviewer must be independently owned from candidate".into());
        }
        let(session,_memory,plan,digest)=self.open_creator_plan(configuration,b)?;
        if configuration["approvedPlanDigest"]!=digest||plan["nativeCandidateQueries"]!=true{
            return Err("E_EVALUATION: exact approved reviewer must admit indexed inspection of actual native candidates".into());
        }
        let protected=configuration["protectedGroups"].as_array().ok_or("E_EVIDENCE: actual protected source groups")?;
        if plan["protectedGroups"].as_array().is_none_or(|groups|groups.iter().any(|group|group.as_str().is_none_or(str::is_empty)||!protected.contains(group))){
            return Err("E_EVIDENCE: construction source exclusions omit an independently protected evaluation group".into());
        }
        if request["acquisitionJob"].is_string(){
            let acquired=self.task_runtime.as_ref().and_then(|runtime|runtime["acquisition"]["protectedGroups"].as_array()).ok_or("E_EVIDENCE: actual acquired model source exclusion policy")?;
            if plan["protectedGroups"].as_array().ok_or("E_EVIDENCE: actual frozen protected groups")?.iter().any(|group|!acquired.contains(group)){
                return Err("E_EVIDENCE: completed native acquisition did not exclude this frozen review's protected groups".into());
            }
        }
        let tasks=plan["tasks"].as_array().filter(|tasks|!tasks.is_empty()&&tasks.len()as u64<=configuration["maximumTasks"].as_u64().unwrap_or(0)).ok_or("E_RESOURCE: actual bounded independent construction tasks")?;
        let obligations=plan["obligations"].as_array().ok_or("E_EVALUATION: actual frozen construction obligations")?;
        if request["obligations"].as_array().is_none_or(|rows|rows.iter().any(|key|key.as_str().is_none_or(str::is_empty)||!obligations.contains(key)))||
            !obligations.iter().any(|key|key=="profile_valid")||plan["inspections"].as_array().is_none_or(Vec::is_empty){
            return Err("E_EVALUATION: frozen actual observations do not cover the complete granted obligation set".into());
        }
        let originals=request["evidence"].as_array().into_iter().flatten().filter(|id|
            id.as_str().and_then(|id|configuration["evidence"].get(id)).is_some_and(|source|source["kind"]=="retained-methodology-candidate")).count();
        if originals>0{
            // Original design promotion is not collection re-admission or
            // an unrelated pre-completed acquisition. The actual separately
            // owned evaluator must include its preservation obligation.
            let target=target(configuration,request)?;
            if originals!=1||request["derivative"]!="K01"||request["mode"]!="original"||
                request["acquisitionJob"].is_string()||!target["expectedRevision"].is_null()||!target["reuseCandidate"].is_null(){
                return Err("E_PERMISSION: promotion requires one selected original design and a new independent Character target".into());
            }
            if !obligations.iter().any(|key|key=="original_character_preservation")||
                request["obligations"].as_array().is_none_or(|rows|!rows.iter().any(|key|key=="original_character_preservation")){
                return Err("E_PENDING: independently owned K01 review must verify preservation and actual operational use of the original construction".into());
            }
            if let Some(selector)=plan["originalPreservation"].get("selector").filter(|v|!v.is_null()){
                if plan["originalPreservation"].as_object().is_none_or(|fields|fields.keys().any(|key|key!="selector")){
                    return Err("E_EVALUATION: source-selecting reviewer template cannot mix preselected preservation bindings".into());
                }
                selector_contract(&session,selector,b)?;
            }else{original_plan(&plan,b)?;}
        }
        validate_tasks(tasks,request,configuration,b)?;
        super::downstream::validate_plan(&plan,request)?;
        let mut ids=BTreeSet::new();let mut inspection_identity_bytes=0u64;
        for inspection in plan["inspections"].as_array().ok_or("E_EVALUATION: actual candidate inspection plan")?{
            let id=operative::field(inspection,"id")?;
            b.charge(u64::try_from(id.len())?.div_ceil(16)+1,0)?;
            inspection_identity_bytes=inspection_identity_bytes.checked_add(u64::try_from(id.len())?.saturating_add(128))
                .filter(|bytes|*bytes<=b.limits.memory_bytes/8)
                .ok_or("E_RESOURCE_EXHAUSTED: exact independent inspection identity index")?;
            if !ids.insert(id)||inspection["maximumPages"].as_u64().is_none_or(|value|value==0)||!inspection["query"].is_object(){
                return Err("E_RESOURCE: unique bounded actual candidate inspections required".into());
            }
        }
        if request["derivative"]=="E09"{super::successor::validate_successor_scope(&plan,configuration)?;}
        let export=session.source.reader.manifest().manifest.exports.get(operative::field(evaluator,"operation")?).ok_or("E_EVALUATION: actual independent review operation absent")?;
        let mechanism=session.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_EVALUATION: actual independent review body absent")?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||!contract.inputs.contains_key(operative::field(evaluator,"requestRole")?)||
            !contract.outputs.contains_key(operative::field(evaluator,"resultRole")?){return Err("E_EVALUATION: actual independent pure review ports do not match the opening grant".into());}
        correspondence_evidence(&session,&plan,b)?;
        Ok((plan,digest))
    }

    pub(super) fn creator_inspect(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let candidate=&state["candidate"];let path=Path::new(operative::field(candidate,"candidateFile")?);
        let(child,_memory)=self.creator_child(path,operative::field(candidate,"revision")?,configuration,b,None)?;
        if child.source.namespace()!=candidate["namespace"]||child.source.reader.manifest().chunk_digest()?.to_string()!=candidate["manifestChunk"]{
            return Err("E_STALE: independent observation opened another actual candidate".into());
        }
        if state["closure"].is_null(){
            let(hash,size)=store::digest_file(path,configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: candidate extent")?,b)?;
            if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_INTEGRITY: candidate bytes changed before independent inspection".into());}
            let closure=child.observe_neutral(&json!({"history":true,"semanticTables":true,"includeOptional":false}),b,cancel)?;
            if closure["complete"]!=true||closure["closure"]["complete"]!=true{return Err("E_INCOMPLETE: actual independently opened native closure is incomplete".into());}
            state["closure"]=closure;return Ok(());
        }
        let completed=state["inspection"].as_array().ok_or("E_INTEGRITY: actual inspection checkpoint")?.len();
        let inspections=state["plan"]["inspections"].as_array().ok_or("E_EVALUATION: actual frozen candidate inspections")?;
        if completed==inspections.len(){state["phase"]=json!("verification");return Ok(());}
        let inspection=inspections.get(completed).ok_or("E_INTEGRITY: native inspection cursor")?;
        let captured=json!({"candidate":public_candidate(candidate),"objective":state["request"]["objective"],"identity":state["request"]["identity"],"obligations":state["request"]["obligations"]});
        let mut query=bind(&inspection["query"],&captured,b,0)?;
        if query.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"operation"|"kind"|"id"|"pointer"|"limit"|"start"|"end"|"mode"|"prefix"|"after"|"upper")))||
            !matches!(query["operation"].as_str(),Some("get"|"range"|"resourceInfo"|"readResource"|"manifestMetadata")){
            return Err("E_PERMISSION: frozen independent inspection must be a bounded native read".into());
        }
        query["namespace"]=candidate["namespace"].clone();query["revision"]=candidate["revision"].clone();
        if query["operation"]=="manifestMetadata"{query["id"]=candidate["object"].clone();}
        let inspection_id=inspection["id"].clone();
        let maximum_pages=inspection["maximumPages"].as_u64().unwrap_or(0);
        let retained_pages=match &state["inspectionPages"]{
            Value::Null=>0,
            Value::Array(pages)=>pages.len(),
            _=>return Err("E_INTEGRITY: actual inspection page checkpoint".into()),
        };
        if let Some(cursor)=state.get("inspectionCursor").filter(|value|!value.is_null()){query["cursor"]=cursor.clone();}
        if retained_pages as u64>=maximum_pages{return Err("E_INCOMPLETE: actual independent query did not finish inside its frozen page bound".into());}
        let result=child.query_metered(&query,b,cancel.clone())?;
        let next=result.get("next").cloned().unwrap_or(Value::Null);let complete=result.get("complete").is_none_or(|complete|complete==true);
        if !complete&&next.is_null(){return Err("E_INCOMPLETE: actual independent candidate inspection has no resumable continuation".into());}
        // Move the existing admitted prefix into the next observation rather
        // than copying every previous page at every step. Restore that prefix
        // exactly if the new page exceeds the genuine inspection budget.
        let prior=std::mem::take(&mut state["inspectionPages"]);
        let prior_null=prior.is_null();
        let mut pages=match prior{Value::Array(pages)=>pages,_=>Vec::new()};
        pages.push(result);
        let mut record=serde_json::Map::new();
        record.insert("id".into(),inspection_id);record.insert("query".into(),query);
        record.insert("pages".into(),Value::Array(pages));record.insert("complete".into(),Value::Bool(complete));
        let mut observation=Value::Object(record);
        let extent=crate::native_program::value_bytes(&observation,b.limits.memory_bytes,0);
        if !matches!(&extent,Ok(bytes) if *bytes<=configuration["maximumInspectionBytes"].as_u64().unwrap_or(0)){
            let retained=observation.as_object_mut().expect("inspection object").remove("pages").expect("inspection pages");
            let mut retained=match retained{Value::Array(pages)=>pages,_=>unreachable!()};
            retained.pop();
            state["inspectionPages"]=if prior_null{Value::Null}else{Value::Array(retained)};
            return match extent{Err(error)=>Err(error),Ok(_)=>Err("E_RESOURCE_EXHAUSTED: actual retained inspection observation extent".into())};
        }
        if complete{state["inspection"].as_array_mut().ok_or("E_INTEGRITY: inspection checkpoint")?.push(observation);state["inspectionPages"]=Value::Null;state["inspectionCursor"]=Value::Null;}
        else{state["inspectionPages"]=observation.as_object_mut().expect("inspection object").remove("pages").expect("inspection pages");state["inspectionCursor"]=next;}
        Ok(())
    }

    pub(super) fn creator_task(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let completed=state["observations"].as_array().ok_or("E_INTEGRITY: actual task observation checkpoint")?.len();
        let tasks=effective_plan(state)["tasks"].as_array().ok_or("E_EVALUATION: actual frozen native tasks")?;
        if completed>0{
            let previous=tasks.get(completed-1).ok_or("E_INTEGRITY: actual downstream task cursor")?;
            let observation=&state["observations"][completed-1];
            if previous.get("downstream").is_some()&&observation["completed"]==true&&observation["downstream"]["complete"]!=true{
                let task=previous.clone();
                return self.creator_downstream_step(configuration,state,&task,completed-1,b,cancel);
            }
        }
        if completed==tasks.len(){state["phase"]=json!(if state["request"]["derivative"]=="E09"{"succession"}else{"review"});return Ok(());}
        let task=tasks.get(completed).ok_or("E_INTEGRITY: actual native test cursor")?;let candidate=&state["candidate"];
        let independent=self.creator_independent_measurement(configuration,state,task,b)?;
        let measured_extent=crate::native_program::value_bytes(independent.as_ref().unwrap_or(&Value::Null),b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: held-out comparison workspace")?;
        let _measured_memory=self.reserve_external(measured_extent)?;
        let preservation_task=effective_plan(state)["originalPreservation"]["bindings"].as_array().is_some_and(|rows|rows.iter().any(|row|row["task"]==task["id"]));
        let(child,_memory)=self.creator_child(Path::new(operative::field(candidate,"candidateFile")?),operative::field(candidate,"revision")?,configuration,b,None)?;
        let export=child.source.reader.manifest().manifest.exports.get(operative::field(task,"operation")?).ok_or("E_INCOMPLETE: actual candidate does not own the frozen operation")?;
        let mechanism=child.source.record("mechanisms",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual independently tested mechanism absent")?;
        let contract:operative::contracts::Contract=serde_json::from_value(mechanism["payload"]["contract"].clone())?;
        if !contract.effects.is_empty()||export.object.namespace.to_string()!=child.source.namespace(){return Err("E_EVALUATION: independent construction tasks must exercise an actually owned pure candidate operation".into());}
        let downstream_operator=if task.get("downstream").is_some(){
            super::downstream::operator_scope(&child,operative::field(task,"operation")?,b)?
        }else{Value::Null};
        let original=state["sourceEvidence"].as_array().into_iter().flatten().find(|row|row["epistemic"]=="retained-original-native-construction");
        let profile=if task["inputBindings"].as_object().is_some_and(|m|m.values().any(|v|v.as_str().is_some_and(|p|p.starts_with("/candidateProfile/")))){
            let export=child.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: candidate profile")?;
            child.source.record("objects",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual candidate profile record")?
        }else{Value::Null};
        let captured=json!({"candidateProfile":profile["payload"],"objective":state["request"]["objective"],"identity":state["request"]["identity"],"obligations":state["request"]["obligations"],
            "retained":original.map(|row|&row["native"]),"candidate":public_candidate(candidate)});
        let mut inputs=independent.as_ref().map(|m|m["input"].clone()).unwrap_or_else(||task["inputs"].clone());
        if let Some(bindings)=task["inputBindings"].as_object(){for(role,pointer)in bindings{
            if role=="revision"||!contract.inputs.contains_key(role){return Err("E_EVALUATION: frozen task binding is outside the actual input contract".into());}
            let pointer=pointer.as_str().filter(|pointer|pointer.starts_with('/')).ok_or("E_TYPE: actual independent input pointer")?;
            let value=captured.pointer(pointer).ok_or("E_EVIDENCE: frozen task requires an unavailable actual input")?;
            if preservation_task{
                let namespace=operative::field(candidate,"namespace")?;
                let local=|v:&Value|v.as_str().is_some_and(|id|SemanticId::from_str(id).is_ok_and(|id|id.namespace.to_string()==namespace));
                if !original_selector(pointer)||(!(pointer=="/identity"||pointer=="/candidate/namespace")&&!local(value)&&
                    !value.as_array().is_some_and(|rows|!rows.is_empty()&&rows.iter().all(local))){
                    return Err("E_EVALUATION: original preservation exercise may select candidate-owned identities, never feed back source or candidate fragment data".into());
                }
            }
            inputs[role]=value.clone();
        }}
        if independent.is_none()&&contract.inputs.contains_key("revision"){inputs["revision"]=candidate["revision"].clone();}
        if independent.is_some()&&inputs.as_object().is_none_or(|m|m.keys().collect::<BTreeSet<_>>()!=contract.inputs.keys().collect::<BTreeSet<_>>()){
            return Err("E_EVIDENCE: held-out observation must exercise the full actual operation input contract".into());
        }
        let call_configuration=super::downstream::call_configuration(configuration,task)?;
        let downstream_input=if task.get("downstream").is_some(){json!(operative::digest("native-downstream-matched-inputs/1",&inputs)?)}else{Value::Null};
        let clock=operative::tasks::StageClock::start()?;
        let invocation=self.creator_call(&child,&json!({"operation":task["operation"],"revision":candidate["revision"],"inputs":inputs,"seed":task["seed"]}),&call_configuration,b,cancel);
        let mut observation=match invocation{
            Ok(result)=>{
                let measured=if let Some(reference)=independent.as_ref(){
                    let actual=&result["result"];
                    let matched=crate::native_program::mechanism_induction::independent_output_match(&reference["scope"]["outputs"],&reference["output"],actual,b)?;
                    json!({"schema":"asterion.independent-mechanism-comparison/1","reference":reference["reference"],
                        "recordDigest":reference["recordDigest"],"inputDigest":reference["inputDigest"],"groups":reference["groups"],
                        "sourceRoots":reference["sourceRoots"],"scopeDigest":operative::digest("independent-measurement-scope",&reference["scope"])?,
                        "expectedOutputDigest":operative::digest("independent-mechanism-output",&reference["output"])?,
                        "actualOutputDigest":operative::digest("independent-mechanism-output",actual)?,"matched":matched})
                }else{Value::Null};
                json!({"task":task["id"],"result":result,"completed":true,"timing":clock.elapsed()?,"actualCandidateRevision":candidate["revision"],"independentMeasurement":measured})
            },
            Err(error)if nonfatal(error.as_ref())=>json!({"task":task["id"],"completed":false,"error":{"code":"native_failure","message":error.to_string()},"timing":clock.elapsed()?,"actualCandidateRevision":candidate["revision"]}),
            Err(error)=>return Err(error),
        };
        if child.source.revision()!=candidate["revision"]{return Err("E_INTEGRITY: independent observation adapted the candidate".into());}
        if task.get("downstream").is_some(){
            if observation["completed"]==true{child.check_output_retention(&observation["result"]["dependencies"],"local",cancel)?;}
            observation["downstreamCandidateOperator"]=downstream_operator;
            observation["downstreamCandidateInputDigest"]=downstream_input;
        }
        if crate::native_program::value_bytes(&observation,b.limits.memory_bytes,0)?>configuration["maximumInspectionBytes"].as_u64().unwrap_or(0){return Err("E_RESOURCE_EXHAUSTED: actual task observation retention".into());}
        state["observations"].as_array_mut().ok_or("E_INTEGRITY: actual task journal")?.push(observation);Ok(())
    }

    fn reviewer_candidate(&self,reviewer:&mut NativeSession,reader:Arc<Reader>,path:&Path,target:&Value,b:&mut Budget<'_>)->Result<Value>{
        let namespace=reader.manifest().manifest.namespace.to_string();let revision=reader.revision().to_string();
        let key=store::owner_key(target,&self.trust,b)?;let epoch=self.trust.minimum_epoch.get(&reader.manifest().manifest.namespace).copied().unwrap_or(0);
        let object=reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual candidate native profile")?.object.to_string();
        let lease=operative::leases::Lease{id:format!("construction-review-{namespace}-{revision}"),namespace:namespace.clone(),revision:revision.clone(),caller:reviewer.source.namespace().into(),
            purpose:"independently inspect this exact privately staged candidate".into(),operations:BTreeSet::from(["query".into()]),selectors:vec![operative::leases::Selector{object:"*".into(),path:String::new()}],
            effects:BTreeSet::new(),not_before:self.now,expires:u64::MAX,cost:b.limits.work,retention:BTreeSet::from(["local".into()]),delegate:false,epoch,parent:None,issuer:namespace.clone()};
        b.charge(6_400_000,0)?;let digest=operative::digest("lease-authority",&lease.body()?)?;
        let proof=json!({"publicKey":hex(&key.verifying_key().to_bytes()),"signature":hex(&key.sign(digest.as_bytes()).to_bytes())});
        let policy=json!({"object":object,"purpose":lease.purpose,"activeLease":lease.id,"leases":[{"lease":lease,"proof":proof}],"bindings":{}});
        let retained=reader.resident_bytes()?.checked_add(crate::native_program::value_bytes(&policy,b.limits.memory_bytes,0)?.checked_mul(8).ok_or("E_LIMIT: review capability retention")?)
            .and_then(|bytes|bytes.checked_add(8192)).ok_or("E_LIMIT: actual review source retention")?;
        if retained>reviewer.available_memory()?/2{return Err("E_RESOURCE_EXHAUSTED: independent actual native source admission".into());}
        let generation=reviewer.leases.lock().map_err(|_|"E_INTERNAL: independent review lease book")?.generation();
        reviewer.clips.lock().map_err(|_|"E_INTERNAL: independent review source scope")?.insert((reviewer.source.namespace().into(),reviewer.source.revision().into(),namespace.clone(),revision.clone()),policy);
        reviewer.dependencies.insert(namespace.clone(),reader.clone());reviewer.pinned_sources.insert((namespace.clone(),revision.clone()),reader);reviewer.dependency_paths.insert(namespace.clone(),path.to_owned());
        Ok(json!({"namespace":namespace,"revision":revision,"object":object,"lease":lease.id,"lease_epoch":epoch,"generation":generation,"selector":"","native_type":"asterion:profile"}))
    }

    pub(super) fn creator_review(&self,configuration:&Value,state:&mut Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<()>{
        let evaluator=&configuration["evaluator"];let candidate=&state["candidate"];
        let path=Path::new(operative::field(candidate,"candidateFile")?);
        let(hash,size)=store::digest_file(path,configuration["maximumCandidateBytes"].as_u64().ok_or("E_RESOURCE: reviewed file extent")?,b)?;
        if candidate["candidateSha256"]!=hash||candidate["candidateBytes"]!=size{return Err("E_STALE: actual candidate changed before final independent review".into());}
        let reader=Arc::new(memory::open_reader(path,Some(operative::field(candidate,"revision")?),false,&self.trust,0,b)?);
        let preservation=if state["sourceEvidence"].as_array().into_iter().flatten().any(|row|row["epistemic"]=="retained-original-native-construction"){
            let (child,_memory)=self.creator_child(path,operative::field(candidate,"revision")?,configuration,b,None)?;
            let export=child.source.reader.manifest().manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: actual independent Character profile")?;
            let profile=child.source.record("objects",&export.object.to_string(),b)?.ok_or("E_INCOMPLETE: actual independent Character profile record")?;
            original_preservation(state,&profile,b)?
        }else{Value::Null};
        let(mut reviewer,_memory)=self.creator_child(Path::new(operative::field(evaluator,"file")?),operative::field(evaluator,"revision")?,configuration,b,None)?;
        if reviewer.source.namespace()!=evaluator["namespace"]||reviewer.source.namespace()==candidate["namespace"]||reviewer.source.namespace()==self.source.namespace(){
            return Err("E_EVALUATION: actual candidate reviewer is not independently owned".into());
        }
        let handle=self.reviewer_candidate(&mut reviewer,reader,path,target(configuration,&state["request"])?,b)?;
        let request=json!({"derivative":state["request"]["derivative"],"identity":state["request"]["identity"],"mode":state["request"]["mode"],
            "expectedRevision":target(configuration,&state["request"])?["expectedRevision"],"authority":target(configuration,&state["request"])?["authority"],
            "obligations":state["request"]["obligations"],"evidence":state["request"]["evidence"],"objective":state["request"]["objective"],
            "candidateNative":handle,"nativeCandidateQueries":true,"native":public_candidate(candidate),"candidateDigest":state["candidateDigest"],
            "candidateRevision":candidate["revision"],"candidateSha256":candidate["candidateSha256"],
            "execution":{"plan":{"namespace":evaluator["namespace"],"revision":evaluator["revision"],"object":evaluator["planObject"]},
                "observations":state["observations"],"closure":state["closure"],"inspections":state["inspection"],"candidateRevision":candidate["revision"],"candidateSha256":candidate["candidateSha256"]},
            "successor":state["successor"],"productionReceipt":state["productionReceipt"],"sourceEvidence":state["sourceEvidence"],
            "reconstruction":state["fitting"],"reconstructionReceipt":state["fittingReceipt"],
            "inductionRequirements":state["inductionRequirements"],"originalPreservation":preservation,
            "originalReviewSelection":state["originalPlanSelection"],"originalResolvedPlanDigest":state["originalResolvedPlanDigest"],
            "originalSpecialistWork":state["originalSpecialistWork"]});
        let extent=crate::native_program::value_bytes(&request,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: actual independent observation context")?;
        let _request=self.reserve_external(extent)?;let mut inputs=serde_json::Map::new();inputs.insert(operative::field(evaluator,"requestRole")?.into(),request);
        let result=self.creator_call(&reviewer,&json!({"operation":evaluator["operation"],"revision":evaluator["revision"],"inputs":inputs,
            "seed":state["plan"]["reviewSeed"]}),configuration,b,cancel)?;
        reviewer.check_output_retention(&result["dependencies"],"local",cancel)?;
        let review=result["result"].get(operative::field(evaluator,"resultRole")?).ok_or("E_EVALUATION: actual frozen reviewer did not return its declared result role")?.clone();
        if review["verifier"]!=evaluator["revision"]||review["independent"]!=true||review["candidateDigest"]!=state["candidateDigest"]||
            review["candidateRevision"]!=candidate["revision"]||review["candidateSha256"]!=candidate["candidateSha256"]{
            return Err("E_EVALUATION: independent result does not bind the actual exercised private file".into());
        }
        let verdicts=review["witnesses"].as_object().ok_or("E_EVALUATION: actual independently issued obligation witnesses")?.iter()
            .map(|(name,witness)|(name.clone(),json!({"verdict":witness["verdict"]}))).collect::<serde_json::Map<_,_>>();
        let downstream=super::downstream::review_summary(state,b)?;
        state["reviewSummary"]=json!({"verifierNamespace":evaluator["namespace"],"verifierRevision":evaluator["revision"],"candidateRevision":candidate["revision"],
            "candidateSha256":candidate["candidateSha256"],"witnesses":verdicts,"independent":true,"actualExecution":true,"downstream":downstream});
        state["originalPreservation"]=preservation;state["review"]=review;state["reviewReceipt"]=result["receipt"].clone();Ok(())
    }
}

#[cfg(test)]mod future_frozen_inputs{
    use super::*;
    #[test]fn a_frozen_input_must_exist_in_actual_captured_state(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        assert!(bind(&json!({"value":{"$observed":"/missing"}}),&json!({"objective":{}}),&mut b,0).is_err());
        assert_eq!(bind(&json!({"value":{"$observed":"/objective/goal"}}),&json!({"objective":{"goal":"retained content"}}),&mut b,0).unwrap(),json!({"value":"retained content"}));
    }
}

#[cfg(test)]mod future_original_coverage{
    use super::*;
    fn source()->Value{json!({"schema":"asterion.retained-methodology-candidate/1","candidate":{"native":{"geometry":{"vertices":[[0,0,0],[1,1,1]],"faces":[[0,1,0]]},"materials":{"skin":{"roughness":0.5}},"pose":{"yaw":0}}},"realization":{"result":{"objects":[]}}})}
    #[test]fn present_material_and_geometry_cannot_be_hidden_by_unavailable_role(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let source=source();
        let inventory=original_inventory(&source,&mut b).unwrap();
        let pose=inventory["rows"].as_array().unwrap().iter().find(|r|r["sourcePointer"]=="/candidate/native/pose").unwrap();
        let mut plan=json!({"originalPreservation":{"bindings":[{"role":"geometry","sourcePointer":"/candidate/native/geometry/vertices"}],"unavailable":{"materials":"missing"},"retainedContext":[{"sourcePointer":"/candidate/native/pose","sourceDigest":pose["digest"],"reason":"contextual pose; retained in original evidence"}]}});
        assert!(original_source_coverage(&source,&plan,&mut b).is_err());
        plan["originalPreservation"]["bindings"]=json!([{"role":"geometry","sourcePointer":"/candidate/native/geometry"},{"role":"materials","sourcePointer":"/candidate/native/materials"}]);
        assert!(original_source_coverage(&source,&plan,&mut b).is_err());
        plan["originalPreservation"]["unavailable"]=json!({});
        assert_eq!(original_source_coverage(&source,&plan,&mut b).unwrap()["complete"],true);
    }
    #[test]fn original_inventory_retains_realized_drawing_voice_and_motion_material(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let mut source=source();
        source["realization"]["result"]["objects"]=json!([
            {"type":"owned:E01-construction","payload":{"native":{"paths":[[0,1],[2,3]]}}},
            {"type":"owned:E04-construction","payload":{"motionConstruction":{"materials":{"skin":0.4},"clock":[0,1]}}},
            {"type":"owned:E06-construction","payload":{"identity":{"vocal":"retained"}}}
        ]);
        let inventory=original_inventory(&source,&mut b).unwrap();let rows=inventory["rows"].as_array().unwrap();
        assert!(rows.iter().any(|r|r["role"]=="representations"&&r["sourcePointer"]=="/realization/result/objects/0/payload/native"));
        assert!(rows.iter().any(|r|r["role"]=="materials"&&r["sourcePointer"]=="/realization/result/objects/1/payload/motionConstruction/materials"));
        assert!(rows.iter().any(|r|r["role"]=="voice"&&r["sourcePointer"]=="/realization/result/objects/2/payload/identity"));
    }
    #[test]fn original_inventory_retains_actual_realized_editable_asset(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);let mut source=source();
        source["realization"]["result"]["objects"]=json!([{"type":"owned:E03-construction","payload":{"asset":{"meshes":[{"vertices":[[0,0,0]]}]}}}]);
        let inventory=original_inventory(&source,&mut b).unwrap();
        assert!(inventory["rows"].as_array().unwrap().iter().any(|r|r["role"]=="geometry"&&r["sourcePointer"]=="/realization/result/objects/0/payload/asset"));
    }
}

#[cfg(test)]mod future_source_selected_review{
    use super::*;
    #[test]fn preservation_exercise_cannot_receive_its_structured_expected_output(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source=json!({"candidate":{"native":{"mesh":{"vertices":[[1,2,3]]}}}});
        let mut plan=json!({"tasks":[{"id":"geometry","inputs":{"mesh":{"vertices":[[1,2,3]]}}}],
            "originalPreservation":{"bindings":[{"task":"geometry","sourcePointer":"/candidate/native/mesh"}]}});
        assert!(check_original_exercise_inputs(&plan,&source,&mut b).is_err());
        plan["tasks"][0]["inputs"]=json!({"mesh":"candidate-local-reference"});
        assert!(check_original_exercise_inputs(&plan,&source,&mut b).is_ok());
    }
    #[test]fn typed_material_nested_in_context_is_not_disposable(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source=json!({"schema":"asterion.retained-methodology-candidate/1","candidate":{"native":{"context":{"camera":"front","materials":{"skin":0.4}}}},"realization":{"result":{"objects":[]}}});
        let inventory=original_inventory(&source,&mut b).unwrap();
        assert!(inventory["rows"].as_array().unwrap().iter().any(|r|r["role"]=="materials"&&r["contextEligible"]==false));
    }
}
