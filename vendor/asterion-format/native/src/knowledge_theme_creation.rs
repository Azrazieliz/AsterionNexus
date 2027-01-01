//! Theme Creation's native, owner-directed first phase, separate from the
//! learned construction of reusable K03 visual systems. The selected K02
//! supplies the actual ontology, not an app-created keyword dictionary.
use super::*;
use crate::operative::{self,Budget};
#[path="knowledge_theme_interpretations.rs"]mod interpretations;
#[path="knowledge_theme_scene.rs"]mod scene;
#[path="knowledge_theme_heavy_atoms.rs"]mod heavy;
#[path="knowledge_theme_affordance.rs"]mod affordance;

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
    let automatic=method["themeInterpretation"].get("automaticDraw");
    let (low,high,count,interpretation_count)=if let Some(policy)=automatic{
        if !policy.is_object()||q.get("count").is_some()||q.get("atomCount").is_some()||q.get("interpretationCount").is_some(){
            return Err("E_SCOPE: the signed automatic draw owns its complete internal population and extent".into())
        }
        let low=usize::try_from(policy["minimumAtoms"].as_u64().filter(|n|*n>0).ok_or("E_INPUT: authored minimum atom count")?)?;
        let high=usize::try_from(policy["maximumAtoms"].as_u64().filter(|n|*n>=low as u64).ok_or("E_INPUT: authored maximum atom count")?)?;
        let count=usize::try_from(policy["population"].as_u64().filter(|n|*n>0).ok_or("E_INPUT: authored population")?)?;
        (low,high,count,1)
    }else{
        let count=usize::try_from(q.get("count").map(|v|v.as_u64().ok_or("E_INPUT: exact Theme population")).transpose()?.unwrap_or(5))?;
        let interpretation_count=usize::try_from(q.get("interpretationCount")
            .map(|v|v.as_u64().filter(|n|*n>0).ok_or("E_INPUT: Theme interpretation count")).transpose()?.unwrap_or(1))?;
        let atoms=usize::try_from(q["atomCount"].as_u64().filter(|n|*n>0).ok_or("E_INPUT: Theme atom count")?)?;
        (atoms,atoms,count,interpretation_count)
    };
    if count==0{return Err("E_INPUT: Theme population must be positive".into());}
    let seed=q["seed"].as_u64().ok_or("E_REPLAY: exact Theme roulette seed")?;
    let exclusions:BTreeSet<_>=strings(&method["selectionPolicy"]["excludedLeaves"])?.into_iter()
        .chain(strings(&taxonomy["excludedLeaves"])?).collect();
    let roots=strings(&taxonomy["roots"])?;
    let pool=target_pool(&nodes,&roots,&exclusions,b)?.into_iter().filter(|id|{
        nodes.get(id).and_then(|n|n["name"].as_str().or_else(||n["label"].as_str()))
            .is_some_and(|name|name.split_whitespace().count()==1)
    }).collect::<Vec<_>>();
    let inheritance=affordance::Index::new(&nodes,&roots,b)?;
    if pool.len()<high{return Err("E_INFEASIBLE: the selected Methodology does not yet contain enough distinct eligible visual atoms".into());}
    let total=count.checked_mul(high).and_then(|n|n.checked_mul(interpretation_count)).ok_or("E_LIMIT: Theme selection extent")?;
    if total as u64>b.limits.work.saturating_sub(b.work){return Err("E_RESOURCE_EXHAUSTED: Theme population work".into());}
    let scores=q.get("scores").cloned().unwrap_or_else(||json!({}));
    check_scores(&scores,b)?;
    // New authoring requests explicitly use the signed expression contract.
    // Previously retained score maps have their own semantics and must not
    // be silently migrated, clamped or reinterpreted.
    if let Some(policy)=q.get("scorePolicy"){
        if policy!="theme-signed-expression/1"{return Err("E_TYPE: Theme score policy".into());}
        check_signed_scores(&scores,method,b)?;
    }
    let keywords=q.get("keywords").cloned().unwrap_or_else(||json!([]));
    if keywords.as_array().is_none_or(|v|v.iter().any(|k|k.as_str().is_none_or(str::is_empty))){
        return Err("E_TYPE: Theme binding keywords".into());
    }
    let constraints=q.get("constraints").cloned().unwrap_or_else(||json!({}));
    if !constraints.is_object(){return Err("E_TYPE: Theme construction circumstances".into());}
    let configured=crate::native_program::value_bytes(&json!([scores,keywords,constraints]),b.limits.memory_bytes,0)?;
    b.charge(configured.div_ceil(16)+1,0)?;
    let mut random=Random(seed);
    let mut candidates=Vec::new();let mut retained=0u64;let mut diagnostics=Vec::new();
    let pool_memory=pool.iter().try_fold(0u64,|sum,id|sum.checked_add(id.len()as u64+64).ok_or("E_LIMIT: Theme pool indexing"))?;
    if pool_memory>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: Theme atom pool".into());}
    for index in 0..count{
        b.charge(pool.len()as u64+1,0)?;
        let mut available=pool.iter().collect::<Vec<_>>();
        let mut selected=Map::new();let mut order=Vec::new();
        // Internal extent and selected identities depend only on the frozen
        // seed and signed lexical population. No owner score, keyword,
        // external reference, or subsequent failed interpretation can reroll.
        let atoms=if automatic.is_some(){low+random.choose(high-low+1)?}else{low};
        for _ in 0..atoms{
            b.charge(1,0)?;
            let id=available.swap_remove(random.choose(available.len())?);
            let atom=&nodes[id.as_str()];
            let name=atom["name"].as_str().or_else(||atom["label"].as_str()).ok_or("E_TYPE: exact lexical atom")?;
            // The complete authored definition is retained, whether its
            // operational fragment is a string, map or typed native object.
            let mut row=json!({"id":id,"name":name,"native":atom});
            if let Some(index)=&inheritance{
                let inherited=index.resolve(id,b)?;
                if inherited.as_object().is_some_and(|m|!m.is_empty()){
                    row["inheritedAffordances"]=inherited;
                }
            }
            let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            retained=retained.checked_add(extent+id.len()as u64+512).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: frozen Theme atom population")?;
            b.charge(extent.div_ceil(16)+1,0)?;
            order.push(id.clone());selected.insert(id.clone(),row);
        }
        let mut selection=json!({"methodology":pin(snapshot),"seed":seed,"index":index,"order":order,"atoms":selected});
        // Only file-authored construction policies are carried here. They
        // are independent of direction and reference evidence and enter the
        // selection's immutable integrity pin.
        if let Some(policy)=method["themeInterpretation"].get("constructionPolicy"){
            if !policy.is_object(){return Err("E_TYPE: authored construction policy".into())}
            selection["constructionPolicy"]=policy.clone();
        }
        let digest=operative::digest_metered("theme-atomic-selection",&selection,&mut|n|b.charge(n,0))?;
        // Even a single requested interpretation must follow the actual
        // authored relation authority when it exists. Multiple variants
        // reuse the same draw instead of activating a different ontology.
        let variants=interpretations::contextual_interpretations(method,&selection,&json!({"scores":scores,"constraints":constraints,"interpretationSearchPolicy":q["interpretationSearchPolicy"]}),interpretation_count,b)?;
        let native=variants.is_some();
        let authored=variants.as_ref().map_or(0,Vec::len);
        // Missing optional affordance data is not a permanent constraint
        // on a lexical atom. An owned learned constructor can still derive
        // additional interpretations; explicitly required authored relation
        // declarations, in contrast, must not be bypassed.
        let required=method["themeInterpretation"]["requiredRelations"].as_array().is_some_and(|v|!v.is_empty());
        // When an exact authored graph is feasible, the acquired Creator
        // may elaborate its meaning without changing that graph or heavy
        // atom construction. An exhausted deterministic enumeration is not
        // exhaustion of learned creative possibilities. Required relations
        // with no feasible authored graph still cannot be bypassed.
        let elaborate=q["interpretationSearchPolicy"]=="operative-diverse-frontier/3"&&required&&authored>0;
        let available=if native&&required&&!elaborate{authored}else{interpretation_count};
        let variants=variants.unwrap_or_default();
        let mut next=variants.iter().cloned();
        if native&&authored<interpretation_count{
            let diagnostic=json!({"selectionIndex":index,"requested":interpretation_count,"authored":authored,"available":available,
                "state":if elaborate{"additional-learned-interpretations-preserve-required-graph"}else if required{"insufficient-distinct-required-relations"}else{"additional-learned-interpretations-needed"}});
            retained=retained.checked_add(crate::native_program::value_bytes(&diagnostic,b.limits.memory_bytes,0)?+512)
                .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: Theme interpretation diagnostics")?;
            diagnostics.push(diagnostic);
        }
        for ordinal in 0..available{
            let mut interpretation=next.next().unwrap_or_else(||{
                if elaborate{
                    // Preserve exact original relation, scene effect, and
                    // hierarchical group authority. This is an invitation
                    // to learned realization, NOT a distinct authored graph.
                    let mut baseline=variants[(ordinal-authored)%authored].clone();
                    baseline["learnedElaborationRequested"]=json!(true);
                    baseline["learnedElaborationBaselineOrdinal"]=json!((ordinal-authored)%authored);
                    baseline
                }else{json!({
                    "schema":"asterion.theme-interpretation/1","state":"requires-owned-learned-construction","ordinal":ordinal,
                    "authoredAffordancesIncomplete":native,
                    "artisticQualityVerified":false})}
            });
            interpretation["operationalClosurePolicy"]=json!(interpretations::OPERATIONAL_POLICY);
            let row=json!({"index":candidates.len(),"selectionIndex":index,"interpretationIndex":ordinal,
                "selection":selection,"selectionDigest":digest,"frozen":true,"interpretation":interpretation});
            let extent=crate::native_program::value_bytes(&row,b.limits.memory_bytes,0)?;
            retained=retained.checked_add(extent+512).filter(|n|*n<=b.limits.memory_bytes/4)
                .ok_or("E_RESOURCE_EXHAUSTED: retained Theme interpretation population")?;
            b.charge(extent.div_ceil(16)+1,0)?;
            candidates.push(row);
        }
    }
    let mut result=json!({"schema":"asterion.theme-creation-plan/1","methodology":pin(snapshot),"seed":seed,
        "atomCount":if automatic.is_some(){Value::Null}else{json!(low)},"population":candidates.len(),"atomicPopulation":count,"interpretationsPerSelection":interpretation_count,
        "interpretationDiagnostics":diagnostics,"eligibleAtomCount":pool.len(),"scores":scores,
        "keywords":keywords,"constraints":constraints,"candidates":candidates,"keywordsInfluencedRoulette":false,
        "state":"frozen-atoms-awaiting-owned-molecular-construction","artisticQualityVerified":false});
    if let Some(policy)=automatic{result["automaticDraw"]=policy.clone();}
    if q["scorePolicy"]=="theme-signed-expression/1"{result["scorePolicy"]=q["scorePolicy"].clone();}
    if q["interpretationSearchPolicy"]=="operative-diverse-frontier/3"{result["interpretationSearchPolicy"]=q["interpretationSearchPolicy"].clone();}
    Ok(result)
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

fn check_signed_scores(scores:&Value,method:&Value,b:&mut Budget<'_>)->Result<()>{
    let declared=method["themeInterpretation"].get("scoreControls");
    let controls=declared.map(|v|v.as_object().ok_or("E_TYPE: authored score controls")).transpose()?;
    if let Some(fields)=controls{
        for(id,field)in fields{
            b.charge(1,0)?;
            if id.is_empty()||field["label"].as_str().is_none_or(str::is_empty){return Err("E_TYPE: authored score control identity".into());}
            let minimum=field.get("minimum").map(|v|v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: authored score minimum")).transpose()?;
            let maximum=field.get("maximum").map(|v|v.as_f64().filter(|n|n.is_finite()).ok_or("E_TYPE: authored score maximum")).transpose()?;
            if minimum.zip(maximum).is_some_and(|(lo,hi)|lo>hi){return Err("E_TYPE: authored score range".into());}
        }
    }
    for(id,value)in scores.as_object().ok_or("E_TYPE: Theme score metadata")?{
        b.charge(1,0)?;
        let n=value.as_f64().filter(|n|n.is_finite()).ok_or("E_INPUT: finite authored score")?;
        if let Some(fields)=controls{
            let field=fields.get(id).ok_or("E_INPUT: score not declared by selected Methodology")?;
            if field["minimum"].as_f64().is_some_and(|lo|n<lo)||field["maximum"].as_f64().is_some_and(|hi|n>hi){
                return Err("E_INPUT: score outside selected Methodology range".into());
            }
        }else if !matches!(id.as_str(),"B"|"E"|"D")||!(-100.0..=100.0).contains(&n){
            // Preserve legacy plans authored before the file retained explicit controls.
            return Err("E_INPUT: legacy Theme expression score must be B, E or D and within -100..+100; omit autonomous X".into());
        }
    }
    Ok(())
}

/// Validate an explicit compositional version without manufacturing missing
/// evidence for an observational Theme. Heavy atoms refer to the original
/// frozen selected atoms; a molecule must account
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
        let members=row["members"].as_array().filter(|v|!v.is_empty()).ok_or("E_INCOMPLETE: heavy atom member roster")?;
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
    if value["sceneRealization"].is_null(){let _=heavy::expanded(value,b)?;}
    scene::validate(value,b)?;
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
    let policy=&selection["constructionPolicy"];
    if policy["componentMembership"]=="shared"&&
        value["heavyAtoms"].as_object().is_some_and(|v|!v.is_empty())&&
        value["molecule"]["hierarchySchema"]!=heavy::SHARED_SCHEMA{
        return Err("E_CONFLICT: authored shared entities require exact component and constituent endpoint identities".into())
    }
    if let Some(roles)=policy.get("castRoles"){
        let rules=roles.as_array().ok_or("E_TYPE: authored cast role constraints")?;
        let cast=map(&value["cast"],b)?;
        for (id,actor) in &cast{
            if actor["id"].as_str()!=Some(*id){return Err("E_IDENTITY: distinct exact participant identity".into())}
        }
        for rule in rules{
            b.branch()?;
            let field=rule["field"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: authored participant attribute")?;
            let expected=rule.get("value").ok_or("E_TYPE: authored participant attribute value")?;
            let lo=rule["minimum"].as_u64().ok_or("E_TYPE: authored minimum participant count")?;
            let hi=rule.get("maximum").map(|v|v.as_u64().filter(|n|*n>=lo).ok_or("E_TYPE: authored maximum participant count")).transpose()?;
            let mut count=0u64;
            for actor in cast.values(){b.charge(1,0)?;if actor.get(field)==Some(expected){count+=1}}
            if count<lo||hi.is_some_and(|v|count>v){return Err("E_CONFLICT: constructed Theme does not meet its authored participant roster".into())}
        }
    }
    Ok(())
}

/// Enact an already authored group plan on a learned, *exact flat*
/// molecular construction. This is a deterministic application of signed
/// source relationships, not an invented creative result. Never discard an
/// extra/conflicting learned relation, change the frozen atoms or scores, or
/// remove local learned relation properties when grouping its endpoints.
pub(crate) fn materialize_authored_molecule(value:&Value,selection:&Value,scores:&Value,expected:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    materialize_molecule_policy(value,selection,scores,expected,false,b)
}
pub(crate) fn materialize_authored_molecule_elaboration(value:&Value,selection:&Value,scores:&Value,expected:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    materialize_molecule_policy(value,selection,scores,expected,true,b)
}
fn materialize_molecule_policy(value:&Value,selection:&Value,scores:&Value,expected:&Value,elaboration:bool,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(hierarchy)=expected.get("molecularConstruction")else{return Ok(None);};
    if !value["molecule"]["hierarchySchema"].is_null(){return Ok(None);}
    if value["heavyAtoms"].as_object().is_some_and(|v|!v.is_empty())||
        value["heavyAtoms"].as_array().is_some_and(|v|!v.is_empty()){return Ok(None);}
    let candidate_bytes=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?;
    let plan_bytes=crate::native_program::value_bytes(expected,b.limits.memory_bytes,0)?;
    if candidate_bytes.saturating_mul(3).saturating_add(plan_bytes.saturating_mul(2))>b.limits.memory_bytes{
        return Err("E_RESOURCE_EXHAUSTED: exact molecular construction workspace".into());
    }
    b.charge(candidate_bytes.div_ceil(16)+plan_bytes.div_ceil(16)+1,0)?;
    validate_frozen(value,selection,scores,b)?;
    let mut flat_expected=expected.clone();
    flat_expected.as_object_mut().ok_or("E_TYPE: actual authored Theme plan")?.remove("molecularConstruction");
    interpretations::witness(value,&flat_expected,b)?;
    let actual=value["molecule"]["relations"].as_array().ok_or("E_TYPE: exact flat molecule relationships")?;
    let planned=expected["relations"].as_array().ok_or("E_TYPE: authored native Theme relations")?;
    if (!elaboration&&actual.len()!=planned.len())||actual.len()<planned.len(){return Ok(None);}
    // Preserve every independently proposed field not owned by the exact
    // authored relation. If it contradicts a signed property, do not
    // transform that proposal.
    let mut chosen=BTreeSet::<usize>::new();
    let mut merged=Vec::new();
    for row in planned{
        b.branch()?;
        let hits=actual.iter().enumerate().filter(|(_,r)|
            (r["type"]==row["type"]||r["kind"]==row["type"])&&r["ports"]==row["ports"]).collect::<Vec<_>>();
        let [(index,original)]=hits.as_slice()else{return Ok(None);};
        if !chosen.insert(*index){return Ok(None);}
        let mut next=row.clone();
        for (key,item) in original.as_object().ok_or("E_TYPE: learned molecular relation")?{
            if key=="ports"{continue;}
            if key=="atomPorts"{
                if item!=&row["ports"]{return Ok(None);}
                continue;
            }
            if let Some(exact)=next.get(key){
                if exact!=item{return Ok(None);}
            }else{next[key]=item.clone();}
        }
        merged.push(next);
    }
    let mut out=value.clone();
    out["heavyAtoms"]=hierarchy["heavyAtoms"].clone();
    let molecule=out["molecule"].as_object_mut().ok_or("E_TYPE: actual molecule")?;
    molecule.insert("hierarchySchema".into(),hierarchy["molecule"]["hierarchySchema"].clone());
    molecule.insert("components".into(),hierarchy["molecule"]["components"].clone());
    molecule.insert("relations".into(),hierarchy["molecule"]["relations"].clone());
    let preserved=|row:&Value,atom_ports:&Value|->Result<Value>{
        let mut matching=merged.iter().filter(|v|v["type"]==row["type"]&&v["ports"]==*atom_ports);
        let source=matching.next().ok_or("E_INTEGRITY: original learned molecular relationship")?;
        if matching.next().is_some(){return Err("E_INTEGRITY: ambiguous learned molecular relationship".into());}
        let mut next=source.clone();
        for (key,item) in row.as_object().ok_or("E_TYPE: authored molecular relationship")?{next[key]=item.clone();}
        Ok(next)
    };
    for row in out["heavyAtoms"].as_object_mut().ok_or("E_TYPE: actual authored heavy atoms")?.values_mut(){
        for internal in row["internalRelations"].as_array_mut().ok_or("E_TYPE: internal heavy atom relationships")?{
            *internal=preserved(internal,&internal["ports"])?;
        }
    }
    for outer in out["molecule"]["relations"].as_array_mut().ok_or("E_TYPE: external molecule relationships")?{
        *outer=preserved(outer,&outer["atomPorts"])?;
    }
    if elaboration&&chosen.len()<actual.len(){
        // Authored heavy group membership and internal relationship
        // meaning remain exactly the same. A learned relation between
        // different groups can be carried through without discarding it
        // or rewriting its constituent atom ports.
        let mut owners=BTreeMap::<String,String>::new();
        for id in selection["atoms"].as_object().ok_or("E_TYPE: frozen Theme atom map")?.keys(){owners.insert(id.clone(),id.clone());}
        for (group,row) in out["heavyAtoms"].as_object().ok_or("E_TYPE: exact heavy groups")?{
            for atom in row["members"].as_array().into_iter().flatten(){
                let id=atom.as_str().ok_or("E_REFERENT: exact heavy group member")?;
                if !owners.contains_key(id){return Err("E_INTEGRITY: heavy group contains unfrozen atom".into())}
                owners.insert(id.to_owned(),group.clone());
            }
        }
        let shared=out["molecule"]["hierarchySchema"]==heavy::SHARED_SCHEMA;
        for (index,row) in actual.iter().enumerate(){
            if chosen.contains(&index){continue}
            b.branch()?;
            let ports=row["ports"].as_object().filter(|v|v.len()>=2).ok_or("E_TYPE: additional learned relation roles")?;
            if row.get("atomPorts").is_some_and(|v|v!=&row["ports"]){return Ok(None)}
            let mut mapped=Map::new();
            for(role,atom)in ports{
                let Some(id)=atom.as_str()else{return Ok(None)};
                let Some(owner)=owners.get(id)else{return Ok(None)};
                if shared{
                    // Flat learned relations identify atoms, not a particular
                    // heavy occurrence. Preserve the ordinary endpoint.
                    let components=out["molecule"]["components"].as_array_mut().ok_or("E_TYPE: shared molecule components")?;
                    if !components.contains(atom){components.push(atom.clone());}
                    mapped.insert(role.clone(),atom.clone());
                }else{mapped.insert(role.clone(),json!(owner));}
            }
            // An additional wholly internal relation would change the
            // exact authored heavy component definition; never invent a
            // new group or silently drop that learned meaning.
            if mapped.values().map(Value::to_string).collect::<BTreeSet<_>>().len()<2{return Ok(None)}
            let mut added=row.clone();added["atomPorts"]=row["ports"].clone();added["ports"]=Value::Object(mapped);
            out["molecule"]["relations"].as_array_mut().ok_or("E_TYPE: actual outer relations")?.push(added);
        }
    }
    validate_frozen(&out,selection,scores,b)?;
    let actual=interpretations::witness(&out,expected,b)?;
    if actual["authoredMolecularConstructionPreserved"]!=true{return Err("E_INTEGRITY: actual authored molecular construction".into());}
    Ok(Some(out))
}

/// Inspect the actual constructed molecule, ignoring renamed local IDs,
/// and (when authored) verify the relation graph chosen before production.
pub(crate) fn interpretation_witness(value:&Value,expected:&Value,b:&mut Budget<'_>)->Result<Value>{
    interpretations::witness(value,expected,b)
}
/// Lower actual learned relationship effect declarations without altering
/// authored atom selection, score, scene manifest or heavy component meaning.
pub(crate) fn materialize_learned_scene(value:&Value,selection:&Value,scores:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    validate_frozen(value,selection,scores,b)?;
    if !value["learnedSceneRealization"].is_null(){return Ok(None)}
    let Some(manifest)=scene::learned_manifest(value,b)?else{return Ok(None)};
    let extent=crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?
        .checked_add(crate::native_program::value_bytes(&manifest,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: actual learned scene materialization")?;
    if extent.checked_mul(3).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual learned scene materialization".into())}
    let mut out=value.clone();out["learnedSceneRealization"]=manifest;
    validate_frozen(&out,selection,scores,b)?;
    Ok(Some(out))
}

/// Independently derive actual raster construction guidance from the
/// selected signed K03's retained native scene effect and solved scene.
pub(crate) fn project_scene(composition:&Value,native:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    scene::project(composition,native,b)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn automatic_theme_draw_owns_variable_extent_and_ignores_external_direction()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut entries=Map::new();let mut ids=Vec::new();
        for i in 0..24{
            let id=format!("atom-{i}");ids.push(id.clone());entries.insert(id.clone(),json!({"id":id,"name":id}));
        }
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{"taxonomy":{
            "roots":["pool"],"nodes":{"pool":{"leaves":ids}},"entries":entries},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{},"automaticDraw":{"minimumAtoms":6,"maximumAtoms":15,"population":5}}}}});
        let mut request=json!({"expected":"r1","seed":52,"scores":{"D":-1.0},"keywords":["forest"],"constraints":{},
            "scorePolicy":"theme-signed-expression/1"});
        let first=plan(&snapshot,&request,&mut b)?;
        request["scores"]=json!({"D":1.0});request["keywords"]=json!(["rain"]);
        request["constraints"]=json!({"reference":{"sourceSha256":"a".repeat(64)}});
        let second=plan(&snapshot,&request,&mut b)?;
        assert_eq!(first["population"],5);
        let mut sizes=BTreeSet::new();
        for (a,z) in first["candidates"].as_array().unwrap().iter().zip(second["candidates"].as_array().unwrap()){
            let len=a["selection"]["atoms"].as_object().unwrap().len();
            assert!((6..=15).contains(&len));sizes.insert(len);
            assert_eq!(a["selectionDigest"],z["selectionDigest"]);assert_eq!(a["selection"],z["selection"]);
        }
        assert!(sizes.len()>1);request["count"]=json!(4);assert!(plan(&snapshot,&request,&mut b).is_err());
        Ok(())
    }
    #[test]fn interpretation_slots_do_not_redraw_frozen_atoms_or_scores(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{"taxonomy":{
            "roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","b","c","d"]}},"entries":{
                "a":{"name":"rain"},"b":{"name":"stone"},"c":{"name":"wind"},"d":{"name":"flame"}}}}}});
        let mut q=json!({"expected":"r1","count":2,"atomCount":3,"seed":5,"scores":{"D":7.},"interpretationCount":1});
        let base=plan(&snapshot,&q,&mut b).unwrap();
        q["interpretationCount"]=json!(4);
        let out=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(out["atomicPopulation"],2);assert_eq!(out["population"],8);
        for group in 0..2{
            let original=&base["candidates"][group]["selectionDigest"];
            for i in 0..4{
                let row=&out["candidates"][group*4+i];
                assert_eq!(&row["selectionDigest"],original);
                assert_eq!(row["selectionIndex"],group);
                assert_eq!(row["interpretationIndex"],i);
            }
        }
        assert_eq!(out["scores"],q["scores"]);
    }
    #[test]fn independently_authored_score_dimensions_are_not_frozen_to_legacy_letters(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let method=json!({"themeInterpretation":{"scoreControls":{
            "repose":{"label":"Repose","minimum":-8.0,"maximum":12.0},
            "scale":{"label":"Scale"}}}});
        assert!(check_signed_scores(&json!({"repose":0.0,"scale":250.0}),&method,&mut b).is_ok());
        assert!(check_signed_scores(&json!({}),&method,&mut b).is_ok());
        assert!(check_signed_scores(&json!({"repose":12.5}),&method,&mut b).is_err());
        assert!(check_signed_scores(&json!({"B":0}),&method,&mut b).is_err());
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{
            "taxonomy":{"roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","z"]}},
                "entries":{"a":{"name":"lantern"},"z":{"name":"water"}}},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{},
                "scoreControls":method["themeInterpretation"]["scoreControls"]}}}});
        let mut q=json!({"expected":"r1","seed":17,"count":1,"atomCount":2,"scores":{"repose":0.0},
            "scorePolicy":"theme-signed-expression/1"});
        let planned=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(planned["scores"],q["scores"]);
        q["scores"]["B"]=json!(0);
        assert!(plan(&snapshot,&q,&mut b).is_err());
    }
    #[test]fn current_expression_scores_freeze_signed_values_and_distinguish_auto_from_zero(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{"taxonomy":{
            "roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","z"]}},"entries":{
                "a":{"name":"lantern"},"z":{"name":"water"}}}}}});
        let mut q=json!({"expected":"r1","count":1,"atomCount":2,"seed":5,"scores":{"B":-100,"D":100},
            "scorePolicy":"theme-signed-expression/1"});
        let auto=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(auto["scorePolicy"],q["scorePolicy"]);
        assert!(auto["scores"].get("E").is_none());
        q["scores"]["E"]=json!(0);
        let neutral=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(neutral["scores"],q["scores"]);
        assert_eq!(auto["candidates"][0]["selectionDigest"],neutral["candidates"][0]["selectionDigest"]);
        q["scores"]["B"]=json!(-101);
        assert!(plan(&snapshot,&q,&mut b).is_err());
        q.as_object_mut().unwrap().remove("scorePolicy");
        let historical=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(historical["scores"],q["scores"]);
        assert!(historical.get("scorePolicy").is_none());
    }
    #[test]fn inherited_affordances_enact_new_lexical_atoms_without_rewriting_their_identity()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{
            "taxonomy":{"roots":["root"],"nodes":{
                "root":{"children":["emissive","reflective"],"leaves":[]},
                "emissive":{"children":["refined"],"leaves":[],"inheritableAffordances":{"/fragment/role":"source","/fragment/bands":["amber"],"/fragment/power":4}},
                "refined":{"children":[],"leaves":["lantern"],"inheritableAffordances":{"/fragment/power":9}},
                "reflective":{"children":[],"leaves":["water"],"inheritableAffordances":{"/fragment/role":"receiver","/fragment/bands":["amber","blue"],"/fragment/power":2}}
            },"entries":{"lantern":{"name":"lantern","sceneBinding":{"regionId":"emitter-region","boundsPath":"/emitter/bounds","scope":"image-plane"}},
                "water":{"name":"water","sceneBinding":{"regionId":"receiver-region","boundsPath":"/receiver/bounds","scope":"image-plane"}}}},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{"reflection":{
                "semantic":"material-response","type":"reflects","ports":{"source":{"requires":{"/fragment/role":"source"}},"target":{"requires":{"/fragment/role":"receiver"}}},
                "sceneEffect":{"schema":"asterion.theme-scene-effect/1","kind":"light-ratio","from":"target","to":"source","ratio":[0.25,0.8]},
                "when":[{"op":"overlaps","left":{"port":"source","path":"/fragment/bands"},"right":{"port":"target","path":"/fragment/bands"}},
                        {"op":"gt","left":{"port":"source","path":"/fragment/power"},"right":{"port":"target","path":"/fragment/power"}}]
            }}}}}});
        let q=json!({"expected":"r1","count":1,"atomCount":2,"seed":5,"scores":{"D":7},"interpretationCount":1});
        let first=plan(&snapshot,&q,&mut b)?;
        let row=&first["candidates"][0];let atom=&row["selection"]["atoms"]["lantern"];
        assert!(atom["native"].get("fragment").is_none());
        assert_eq!(atom["inheritedAffordances"]["/fragment/power"]["value"],9);
        assert_eq!(atom["inheritedAffordances"]["/fragment/power"]["sources"][0]["ancestor"],"refined");
        assert_eq!(row["interpretation"]["relations"][0]["type"],"reflects");
        assert_eq!(row["interpretation"]["relations"][0]["ports"],json!({"source":"lantern","target":"water"}));
        let first_plan=&row["interpretation"];
        let composition=json!({"atoms":row["selection"]["atoms"],"scores":q["scores"],"heavyAtoms":{},
            "molecule":{"components":["lantern","water"],"relations":first_plan["relations"]},
            "sceneRealization":first_plan["sceneRealization"]});
        let native=json!({"emitter":{"bounds":[0.1,0.2,0.3,0.4]},"receiver":{"bounds":[0.4,0.2,0.8,0.6]}});
        let projected=project_scene(&composition,&native,&mut b)?.unwrap();
        assert_eq!(projected["state"],"actual-source-bound-theme-realization");
        let relation=&projected["artworkObservation"]["relations"][0];
        assert_eq!(relation["kind"],"light-ratio");assert_eq!(relation["ratio"],json!([0.25,0.8]));
        assert_eq!(relation["from"],"receiver-region");assert_eq!(relation["to"],"emitter-region");
        // Another newly introduced leaf gains the already authored process,
        // without changing any relation declaration or training the producer.
        snapshot["data"]["methodology"]["taxonomy"]["nodes"]["refined"]["leaves"]=json!(["candle"]);
        snapshot["data"]["methodology"]["taxonomy"]["entries"].as_object_mut().unwrap().remove("lantern");
        snapshot["data"]["methodology"]["taxonomy"]["entries"]["candle"]=json!({"name":"candle","sceneBinding":{"regionId":"emitter-region","boundsPath":"/emitter/bounds","scope":"image-plane"}});
        let second=plan(&snapshot,&q,&mut b)?;
        assert_eq!(second["candidates"][0]["interpretation"]["relations"][0]["ports"],json!({"source":"candle","target":"water"}));
        // The explicit source-specific property takes precedence over the
        // inherited general case: a cold depiction cannot act as emitter.
        snapshot["data"]["methodology"]["taxonomy"]["entries"]["candle"]["fragment"]=json!({"power":0});
        let direct=plan(&snapshot,&q,&mut b)?;
        assert_eq!(direct["candidates"][0]["interpretation"]["state"],"requires-owned-learned-construction");
        assert!(direct["candidates"][0]["selection"]["atoms"]["candle"]["inheritedAffordances"].get("/fragment/power").is_none());
        Ok(())
    }
    #[test]fn scores_and_circumstances_select_compatible_actual_relations_without_redrawing_atoms(){
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let port=|role:&str,path:&str|json!({"port":role,"path":path});
        let context=|group:&str,path:&str|json!({"context":group,"path":path});
        let compare=|op:&str,left:Value,right:Value|json!({"op":op,"left":left,"right":right});
        let rule=|type_:&str,floor:f64,place:&str|json!({"semantic":"material-response","type":type_,
            "ports":{"source":{"requires":{"/fragment/role":"prop"}},"target":{"requires":{"/fragment/role":"prop"}}},
            "when":[compare("gt",port("source","/fragment/energy"),port("target","/fragment/energy")),
                compare("overlaps",port("source","/fragment/bands"),port("target","/fragment/bands")),
                compare("ge",context("scores","/D"),json!({"literal":floor})),
                compare("eq",context("constraints","/environment"),json!({"literal":place}))]});
        let snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{"taxonomy":{
            "roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","z"]}},"entries":{
                "a":{"name":"lantern","fragment":{"role":"prop","energy":9,"bands":["amber"]}},
                "z":{"name":"water","fragment":{"role":"prop","energy":2,"bands":["amber","blue"]}}}},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","relations":{
                "reflection":rule("reflects",7.,"waterfront"),"scattering":rule("scatters",2.,"mist")}}}}});
        let mut q=json!({"expected":"r1","count":1,"atomCount":2,"seed":5,"scores":{"D":9},
            "constraints":{"environment":"waterfront"},"interpretationCount":1});
        let first=plan(&snapshot,&q,&mut b).unwrap();let rel=&first["candidates"][0]["interpretation"]["relations"][0];
        assert_eq!(rel["type"],"reflects");assert_eq!(rel["ports"]["source"],"a");assert_eq!(rel["ports"]["target"],"z");
        q["scores"]["D"]=json!(4);q["constraints"]["environment"]=json!("mist");
        let second=plan(&snapshot,&q,&mut b).unwrap();let rel=&second["candidates"][0]["interpretation"]["relations"][0];
        assert_eq!(rel["type"],"scatters");assert_eq!(rel["ports"]["source"],"a");
        assert_eq!(first["candidates"][0]["selectionDigest"],second["candidates"][0]["selectionDigest"]);
        assert_ne!(first["candidates"][0]["interpretation"]["relationshipDigest"],second["candidates"][0]["interpretation"]["relationshipDigest"]);
        q["constraints"].as_object_mut().unwrap().remove("environment");
        let missing=plan(&snapshot,&q,&mut b).unwrap();
        assert_eq!(missing["candidates"][0]["interpretation"]["state"],"requires-owned-learned-construction");
        let mut incompatible=snapshot.clone();
        incompatible["data"]["methodology"]["taxonomy"]["entries"]["z"]["fragment"]["bands"]=json!(["blue"]);
        q["constraints"]["environment"]=json!("mist");
        assert_eq!(plan(&incompatible,&q,&mut b).unwrap()["candidates"][0]["interpretation"]["state"],"requires-owned-learned-construction");
    }

    #[test]fn requested_learned_elaboration_retains_required_exact_authored_heavy_graph()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let mut snapshot=json!({"namespace":"method","revision":"r1","data":{"methodology":{
            "taxonomy":{"roots":["pool"],"nodes":{"pool":{"children":[],"leaves":["a","z"]}},"entries":{
                "a":{"name":"lantern","fragment":{"role":"source"}},
                "z":{"name":"water","fragment":{"role":"receiver"}}}},
            "themeInterpretation":{"schema":"asterion.theme-interpretation-authority/1","requiredRelations":["reflection"],
                "relations":{"reflection":{"semantic":"material-response","type":"reflects",
                    "ports":{"source":{"requires":{"/fragment/role":"source"}},"target":{"requires":{"/fragment/role":"receiver"}}}}},
                "heavyAtomRules":{"assembly":{"type":"paired-material","requiresRelations":["reflection"]}}}}}});
        let mut q=json!({"expected":"r1","count":1,"atomCount":2,"seed":5,"scores":{"D":9},"interpretationCount":3,
            "interpretationSearchPolicy":"operative-diverse-frontier/2"});
        let old=plan(&snapshot,&q,&mut b)?;assert_eq!(old["population"],1);
        assert!(old.get("interpretationSearchPolicy").is_none());
        q["interpretationSearchPolicy"]=json!("operative-diverse-frontier/3");
        let fresh=plan(&snapshot,&q,&mut b)?;assert_eq!(fresh["population"],3);
        let baseline=&fresh["candidates"][0];assert_eq!(baseline["selection"],old["candidates"][0]["selection"]);
        let expected=&baseline["interpretation"];
        assert!(expected["molecularConstruction"].is_object());
        for row in fresh["candidates"].as_array().unwrap().iter().skip(1){
            assert_eq!(row["selectionDigest"],baseline["selectionDigest"]);
            let actual=&row["interpretation"];
            assert_eq!(actual["state"],"authored-relational-construction");
            assert_eq!(actual["learnedElaborationRequested"],true);
            for key in ["relations","relationshipDigest","molecularConstruction","sceneRealization"]{assert_eq!(actual[key],expected[key]);}
            assert_eq!(actual["artisticQualityVerified"],false);
        }
        // With no feasible authored required graph, never create a lexical
        // fallback that silently omits the required relation.
        snapshot["data"]["methodology"]["taxonomy"]["entries"]["z"]["fragment"]["role"]=json!("other");
        assert_eq!(plan(&snapshot,&q,&mut b)?["population"],0);
        Ok(())
    }

}
