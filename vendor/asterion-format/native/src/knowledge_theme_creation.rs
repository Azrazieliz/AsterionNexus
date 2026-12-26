//! Theme Creation's native, owner-directed first phase, separate from the
//! learned construction of reusable K03 visual systems. The selected K02
//! supplies the actual ontology, not an app-created keyword dictionary.
use super::*;
use crate::operative::{self,Budget};

/// Select independently from the authored lexical atom pool. User scores and
/// binding keywords are carried forward but never influence the roulette.
/// There is no prescribed upper population beyond actual work/retention.
pub(crate) fn plan(snapshot:&Value,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    if q["expected"]!=snapshot["revision"]{return Err("E_REVISION_CONFLICT: exact Theme Creation Methodology revision".into());}
    let method=knowledge(snapshot,"methodology");
    let taxonomy=&method["taxonomy"];
    let bytes=crate::native_program::value_bytes(method,b.limits.memory_bytes,0)?;
    if bytes>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: Theme atom selection Methodology".into());}
    b.charge(bytes.div_ceil(32)+1,0)?;
    let nodes=taxonomy_nodes(taxonomy)?;
    let count=usize::try_from(q.get("count").map(|v|v.as_u64().ok_or("E_INPUT: exact Theme population")).transpose()?.unwrap_or(5))?;
    let atoms=usize::try_from(q["atomCount"].as_u64().filter(|n|*n>0).ok_or("E_INPUT: Theme atom count")?)?;
    if count==0{return Err("E_INPUT: Theme population must be positive".into());}
    let seed=q["seed"].as_u64().ok_or("E_REPLAY: exact Theme roulette seed")?;
    let exclusions:BTreeSet<_>=strings(&method["selectionPolicy"]["excludedLeaves"])?.into_iter()
        .chain(strings(&taxonomy["excludedLeaves"])?).collect();
    let roots=strings(&taxonomy["roots"])?;
    let pool=target_pool(&nodes,&roots,&exclusions,b)?.into_iter().filter(|id|{
        nodes.get(id).and_then(|n|n["name"].as_str().or_else(||n["label"].as_str()))
            .is_some_and(|name|name.split_whitespace().count()==1)
    }).collect::<Vec<_>>();
    if pool.len()<atoms{return Err("E_INFEASIBLE: the selected Methodology does not yet contain enough distinct eligible visual atoms".into());}
    let total=count.checked_mul(atoms).ok_or("E_LIMIT: Theme selection extent")?;
    if total as u64>b.limits.work.saturating_sub(b.work){return Err("E_RESOURCE_EXHAUSTED: Theme population work".into());}
    let scores=q.get("scores").cloned().unwrap_or_else(||json!({}));
    check_scores(&scores,b)?;
    let keywords=q.get("keywords").cloned().unwrap_or_else(||json!([]));
    if keywords.as_array().is_none_or(|v|v.iter().any(|k|k.as_str().is_none_or(str::is_empty))){
        return Err("E_TYPE: Theme binding keywords".into());
    }
    let constraints=q.get("constraints").cloned().unwrap_or_else(||json!({}));
    if !constraints.is_object(){return Err("E_TYPE: Theme construction circumstances".into());}
    let configured=crate::native_program::value_bytes(&json!([scores,keywords,constraints]),b.limits.memory_bytes,0)?;
    b.charge(configured.div_ceil(16)+1,0)?;
    let mut random=Random(seed);
    let mut candidates=Vec::new();let mut retained=0u64;
    let pool_memory=pool.iter().try_fold(0u64,|sum,id|sum.checked_add(id.len()as u64+64).ok_or("E_LIMIT: Theme pool indexing"))?;
    if pool_memory>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: Theme atom pool".into());}
    for index in 0..count{
        b.charge(pool.len()as u64+1,0)?;
        let mut available=pool.iter().collect::<Vec<_>>();
        let mut selected=Map::new();let mut order=Vec::new();
        for _ in 0..atoms{
            b.charge(1,0)?;
            let id=available.swap_remove(random.choose(available.len())?);
            let atom=&nodes[id.as_str()];
            let name=atom["name"].as_str().or_else(||atom["label"].as_str()).ok_or("E_TYPE: exact lexical atom")?;
            // The complete authored definition is retained, whether its
            // operational fragment is a string, map or typed native object.
            let row=json!({"id":id,"name":name,"native":atom});
            let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            retained=retained.checked_add(extent+id.len()as u64+512).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: frozen Theme atom population")?;
            b.charge(extent.div_ceil(16)+1,0)?;
            order.push(id.clone());selected.insert(id.clone(),row);
        }
        let selection=json!({"methodology":pin(snapshot),"seed":seed,"index":index,"order":order,"atoms":selected});
        let digest=operative::digest_metered("theme-atomic-selection",&selection,&mut|n|b.charge(n,0))?;
        candidates.push(json!({"index":index,"selection":selection,"selectionDigest":digest,"frozen":true}));
    }
    Ok(json!({"schema":"asterion.theme-creation-plan/1","methodology":pin(snapshot),"seed":seed,
        "atomCount":atoms,"population":count,"eligibleAtomCount":pool.len(),"scores":scores,
        "keywords":keywords,"constraints":constraints,"candidates":candidates,"keywordsInfluencedRoulette":false,
        "state":"frozen-atoms-awaiting-owned-molecular-construction","artisticQualityVerified":false}))
}

fn map<'a>(value:&'a Value,b:&mut Budget<'_>)->Result<BTreeMap<&'a str,&'a Value>>{
    let mut result=BTreeMap::new();
    if let Some(rows)=value.as_object(){for(id,row)in rows{b.charge(1,0)?;if id.is_empty()||result.insert(id.as_str(),row).is_some(){return Err("E_IDENTITY: Theme composition identity".into());}}}
    else if let Some(rows)=value.as_array(){for row in rows{b.charge(1,0)?;let id=row["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_IDENTITY: Theme composition record")?;
        if result.insert(id,row).is_some(){return Err("E_IDENTITY: duplicate Theme composition identity".into());}}}
    else{return Err("E_TYPE: Theme composition roster".into());}
    Ok(result)
}
fn check_scores(scores:&Value,b:&mut Budget<'_>)->Result<()>{
    for(id,value)in scores.as_object().ok_or("E_TYPE: Theme score metadata")?{
        b.charge(1,0)?;
        if id.is_empty()||value.as_f64().is_none_or(|n|!n.is_finite()){return Err("E_TYPE: finite authored Theme score".into());}
    }Ok(())
}

/// Validate an explicit compositional version without manufacturing missing
/// evidence for an observational Theme. Heavy atoms are exactly the original
/// selected atoms grouped in one to three members; a molecule must account
/// for every atom, with exact component relationship endpoints.
pub(crate) fn validate(value:&Value,b:&mut Budget<'_>)->Result<()>{
    if value.is_null(){return Ok(());}
    if !value.is_object(){return Err("E_TYPE: authored Theme composition".into());}
    let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: Theme composition validation workspace".into());}
    b.charge(extent.div_ceil(16)+1,0)?;
    let atoms=map(&value["atoms"],b)?;
    let heavy=if value["heavyAtoms"].is_null(){BTreeMap::new()}else{map(&value["heavyAtoms"],b)?};
    if atoms.is_empty(){return Err("E_INCOMPLETE: frozen Theme atoms".into());}
    for(id,row)in &atoms{
        if !row.is_object()||row.get("id").is_some_and(|v|v.as_str()!=Some(*id)){
            return Err("E_IDENTITY: frozen Theme atom".into());
        }
    }
    for(id,row)in &heavy{
        if atoms.contains_key(id)||!row.is_object()||row.get("id").is_some_and(|v|v.as_str()!=Some(*id)){
            return Err("E_IDENTITY: distinct heavy atom".into());
        }
        let members=row["members"].as_array().filter(|v|(1..=3).contains(&v.len())).ok_or("E_INCOMPLETE: heavy atom member roster")?;
        let mut unique=BTreeSet::new();
        for member in members{
            let member=member.as_str().ok_or("E_TYPE: heavy atom member")?;
            if !atoms.contains_key(member)||!unique.insert(member){return Err("E_CONFLICT: heavy atom must preserve distinct frozen atoms".into());}
        }
    }
    let molecule=value["molecule"].as_object().ok_or("E_INCOMPLETE: actual molecular realization")?;
    let components=molecule.get("components").and_then(Value::as_array).ok_or("E_TYPE: molecular component roster")?;
    let mut selected=BTreeSet::new();let mut covered=BTreeSet::new();
    for component in components{
        b.charge(1,0)?;let id=component.as_str().ok_or("E_TYPE: molecular component identity")?;
        if !selected.insert(id){return Err("E_CONFLICT: repeated molecular component identity".into());}
        if atoms.contains_key(id){covered.insert(id);}
        else if let Some(row)=heavy.get(id){for member in row["members"].as_array().unwrap(){covered.insert(member.as_str().unwrap());}}
        else{return Err("E_CONFLICT: molecule uses an unfrozen component".into());}
    }
    if covered.len()!=atoms.len()||atoms.keys().any(|id|!covered.contains(id)){return Err("E_INCOMPLETE: molecular realization lost a frozen atom".into());}
    if let Some(relations)=molecule.get("relations"){
        for relation in relations.as_array().ok_or("E_TYPE: molecular relationship roster")?{
            b.charge(1,0)?;
            let ports=relation["ports"].as_object().ok_or("E_TYPE: typed molecular relation ports")?;
            for port in ports.values(){
                if port.as_str().is_none_or(|id|!selected.contains(id)){
                    return Err("E_CONFLICT: molecular relation refers to a component outside the realization".into());
                }
            }
        }
    }
    if let Some(scores)=value.get("scores"){check_scores(scores,b)?;}
    Ok(())
}
/// A complete learned proposal is judged against the independent frozen
/// selection, not against an assistant-supplied approximation of its inputs.
pub(crate) fn validate_frozen(value:&Value,selection:&Value,scores:&Value,b:&mut Budget<'_>)->Result<()>{
    validate(value,b)?;
    if value["atoms"]!=selection["atoms"]{
        return Err("E_CONFLICT: constructed Theme does not retain the exact independent atom selection".into());
    }
    check_scores(scores,b)?;
    if value["scores"]!=*scores{return Err("E_CONFLICT: constructed Theme changed the owner-authored scores".into());}
    Ok(())
}
